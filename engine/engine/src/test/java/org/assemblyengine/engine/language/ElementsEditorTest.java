package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.junit.jupiter.api.Test;

/// What the editor offers and says for a member that names a list of elements: the names of the
/// elements in the completion of a string of the list, the references and the definition of a name
/// in the list as for a member that names one element, and the type in the hover.
class ElementsEditorTest {
  private static final String SITE = "site test { uses = [\"example.roads\"] }";
  private static final EditorResult.Kind JUNCTION = junction();
  private static final EditorResult.Kind ROAD =
      new EditorResult.Kind(
          "example.roads",
          "road",
          Map.of(),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of(),
          Map.of(),
          Map.of());
  private static final String DESIGN =
      """
      junction hub {
        arms = ["north", "east", "north"]
        spur = "east"
      }

      road north {}

      road east {}
      """;

  private static EditorResult.Kind junction() {
    var members = new LinkedHashMap<String, String>();
    members.put("arms", "ELEMENTS");
    members.put("spur", "ELEMENT");
    return new EditorResult.Kind(
        "example.roads",
        "junction",
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("spur"),
        Map.of(),
        Map.of());
  }

  private static EditorQueries queries(String design) {
    return new EditorQueries(
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(JUNCTION, ROAD), Map.of(), List.of())),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of())));
  }

  private static List<String> labels(List<EditorQuery.Completion> items) {
    return items.stream().map(EditorQuery.Completion::label).toList();
  }

  @Test
  void aStringOfTheListOffersTheElementsOfTheDesignOnceEachInCodePointOrder() {
    assertEquals(
        List.of(
            new EditorQuery.Completion("east", EditorQuery.CompletionKind.ELEMENT, "road"),
            new EditorQuery.Completion("hub", EditorQuery.CompletionKind.ELEMENT, "junction"),
            new EditorQuery.Completion("north", EditorQuery.CompletionKind.ELEMENT, "road")),
        queries(DESIGN).completion("a.ae", DESIGN.indexOf("\"north\"") + 1));
  }

  @Test
  void aStringStillBeingWrittenInTheListOffersTheElementsToo() {
    String design = "junction hub {\n  arms = [\"north\", \"ea";

    assertEquals(
        List.of("east"),
        labels(queries(design + "\n}\nroad east {}\n").completion("a.ae", design.length())));
  }

  @Test
  void aNameOffersOnlyTheElementsThatStartWithWhatIsWrittenBeforeTheCursor() {
    String design = DESIGN.replace("\"north\", \"east\"", "\"north\", \"e\"");

    assertEquals(
        List.of("east"), labels(queries(design).completion("a.ae", design.indexOf("\"e\"") + 2)));
  }

  @Test
  void theCursorOutsideAStringOfTheListOffersNothing() {
    int open = DESIGN.indexOf('[') + 1;
    int afterClosingQuote = DESIGN.indexOf("\"north\"") + 7;
    int closed = DESIGN.indexOf(']') + 1;

    assertEquals(List.of(), queries(DESIGN).completion("a.ae", open));
    assertEquals(List.of(), queries(DESIGN).completion("a.ae", afterClosingQuote));
    assertEquals(List.of(), queries(DESIGN).completion("a.ae", closed));
  }

  @Test
  void aNameOfTheListHasItsDefinitionAtTheElementItNames() {
    int name = DESIGN.indexOf("\"east\"") + 2;

    List<EditorQuery.Range> found = queries(DESIGN).definition("a.ae", name);

    assertEquals(1, found.size());
    assertEquals(DESIGN.indexOf("road east"), found.getFirst().start());
  }

  @Test
  void theReferencesToAnElementAreTheStringsOfTheListAndOfTheSingleMemberThatNameIt() {
    int declaration = DESIGN.indexOf("east {");

    List<Integer> places =
        queries(DESIGN).references("a.ae", declaration, EditorQuery.Declaration.OMIT).stream()
            .map(EditorQuery.Range::start)
            .toList();

    assertEquals(List.of(DESIGN.indexOf("\"east\""), DESIGN.lastIndexOf("\"east\"")), places);
  }

  @Test
  void aRepeatedNameIsReferencedAtEachStringAndAClickOnOneFindsTheSameElement() {
    int declaration = DESIGN.indexOf("north {");
    int second = DESIGN.lastIndexOf("\"north\"");

    List<Integer> places =
        queries(DESIGN).references("a.ae", declaration, EditorQuery.Declaration.OMIT).stream()
            .map(EditorQuery.Range::start)
            .toList();

    assertEquals(List.of(DESIGN.indexOf("\"north\""), second), places);
    assertEquals(
        DESIGN.indexOf("road north"),
        queries(DESIGN).definition("a.ae", second + 2).getFirst().start());
  }

  @Test
  void aStringOfANameInAnInnerListOrAnotherMemberIsNoReference() {
    String design = DESIGN.replace("\"north\", \"east\", \"north\"", "[\"north\"], \"east\"");

    assertEquals(
        List.of(),
        queries(design)
            .references("a.ae", design.indexOf("north {"), EditorQuery.Declaration.OMIT));
  }

  @Test
  void theHoverOfAListMemberGivesItsTypeAndPresence() {
    var doc = queries(DESIGN).hover("a.ae", DESIGN.indexOf("arms")).orElseThrow().doc();

    assertEquals("arms: ELEMENTS (required)", doc.title());
    assertTrue(doc.summary().contains("list of element names"), doc.summary());
  }

  @Test
  void theNamesAProtectionAllowsAreOfferedFoundAndExplainedAsAListMemberIs() {
    String design =
        """
        protection bore {
          box = { min = [0, 0, 0] max = [1, 1, 1] }
          allows = [north, ea]
        }

        road north {}

        road east {}
        """;
    int allowed = design.indexOf("north, ea");
    EditorQueries queries = queries(design);

    assertEquals(List.of("east"), labels(queries.completion("a.ae", design.indexOf("ea]") + 2)));
    assertEquals(
        design.indexOf("road north"), queries.definition("a.ae", allowed + 2).getFirst().start());
    assertEquals(
        List.of(allowed),
        queries
            .references("a.ae", design.indexOf("north {}"), EditorQuery.Declaration.OMIT)
            .stream()
            .map(EditorQuery.Range::start)
            .toList());
    var doc = queries.hover("a.ae", design.indexOf("allows")).orElseThrow().doc();
    assertEquals("allows: ELEMENTS (optional)", doc.title());
    assertTrue(doc.summary().contains("may write in the box"), doc.summary());
    String members = "protection bore {\n  ";
    assertEquals(
        List.of("allows", "box"), labels(queries(members).completion("a.ae", members.length())));
  }

  @Test
  void theMembersOfTheKindAreOfferedWithTheNameOfTheirType() {
    String design = "junction hub {\n  ";

    assertEquals(
        List.of(
            new EditorQuery.Completion("arms", EditorQuery.CompletionKind.MEMBER, "ELEMENTS"),
            new EditorQuery.Completion("spur", EditorQuery.CompletionKind.MEMBER, "ELEMENT")),
        queries(design).completion("a.ae", design.length()));
  }
}
