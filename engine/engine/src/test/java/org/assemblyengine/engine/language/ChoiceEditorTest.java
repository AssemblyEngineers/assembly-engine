package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// What the editor offers and says for an optional member and for a choice: the words of a choice
/// in the editor's completion, and a member's type, presence and words in its hover.
class ChoiceEditorTest {
  private static final String SITE = "site test { uses = [\"example.roads\"] }";
  private static final EditorResult.Kind ROUTE = route();

  private static EditorResult.Kind route() {
    var members = new LinkedHashMap<String, String>();
    members.put("class", "RESOURCE_ID");
    members.put("grade", "CHOICE");
    members.put("mode", "CHOICE");
    members.put("solved", "DATA_FILE");
    return new EditorResult.Kind(
        "example.roads",
        "route",
        members,
        List.of(),
        List.of(),
        Optional.empty(),
        Set.of("grade", "solved"),
        Map.of("mode", List.of("viaduct", "tunnel", "surface"), "grade", List.of("steep", "flat")),
        Map.of());
  }

  private static EditorResult result(String design) {
    return new EditorResult(
        List.of(),
        Map.of(
            "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
            "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
        List.of(),
        Optional.empty(),
        Optional.of(
            new EditorResult.Metadata(List.of(ROUTE), Map.of(), List.of("minecraft:stone"))),
        Optional.empty(),
        new EditorResult.Status(
            new EditorResult.Stored.Unselected(), new EditorResult.Stored.Unselected(), List.of()));
  }

  private static EditorQueries queries(String design) {
    return new EditorQueries(result(design));
  }

  private static EditorQuery.Completion word(String label) {
    return new EditorQuery.Completion(label, EditorQuery.CompletionKind.CHOICE, "CHOICE");
  }

  @Test
  void aChoiceValueOffersEachWordOnceInCodePointOrderWhateverTheDeclarationOrder() {
    String design = "route r { mode = ";

    assertEquals(
        List.of(word("surface"), word("tunnel"), word("viaduct")),
        queries(design).completion("a.ae", design.length()));
  }

  @Test
  void aChoiceValueOffersEveryWordWhateverIsWritten() {
    String design = "route r { mode = t";

    assertEquals(
        List.of(word("surface"), word("tunnel"), word("viaduct")),
        queries(design).completion("a.ae", design.length()));
  }

  @Test
  void anOptionalChoiceOffersItsOwnWords() {
    String design = "route r { grade = ";

    assertEquals(
        List.of(word("flat"), word("steep")), queries(design).completion("a.ae", design.length()));
  }

  @Test
  void aBlockBodyOffersTheMembersItDoesNotHoldIncludingTheOptionalOnesWithTheirTypes() {
    String design = "route r { mode = tunnel\n  ";

    assertEquals(
        List.of(
            new EditorQuery.Completion("class", EditorQuery.CompletionKind.MEMBER, "RESOURCE_ID"),
            new EditorQuery.Completion("grade", EditorQuery.CompletionKind.MEMBER, "CHOICE"),
            new EditorQuery.Completion("solved", EditorQuery.CompletionKind.MEMBER, "DATA_FILE")),
        queries(design).completion("a.ae", design.length()));
  }

  @Test
  void aMemberHoverGivesItsTypeItsPresenceAndTheWordsOfAChoiceInDeclarationOrder() {
    String design = "route r { mode = tunnel grade = flat solved = \"x\" }";
    var queries = queries(design);

    var mode = queries.hover("a.ae", design.indexOf("mode")).orElseThrow().doc();
    var grade = queries.hover("a.ae", design.indexOf("grade")).orElseThrow().doc();
    var solved = queries.hover("a.ae", design.indexOf("solved")).orElseThrow().doc();

    assertEquals("mode: CHOICE (required)", mode.title());
    assertEquals(List.of("viaduct", "tunnel", "surface"), mode.sections().getFirst().items());
    assertEquals("grade: CHOICE (optional)", grade.title());
    assertEquals(List.of("steep", "flat"), grade.sections().getFirst().items());
    assertEquals("solved: DATA_FILE (optional)", solved.title());
    assertEquals(List.of(), solved.sections());
  }

  @Test
  void aKindHoverMarksTheOptionalMembersAndGivesTheWordsOfAChoice() {
    String design = "route r {}";

    var doc = queries(design).hover("a.ae", 0).orElseThrow().doc();

    assertTrue(doc.title().contains("grade?: CHOICE"), doc.title());
    assertTrue(doc.title().contains("solved?: DATA_FILE"), doc.title());
    assertTrue(doc.title().contains("mode: CHOICE"), doc.title());
    String members = String.join("\n", doc.sections().getFirst().items());
    assertTrue(members.contains("`grade` (CHOICE, optional)"), members);
    assertTrue(members.contains("`mode` (CHOICE, required)"), members);
    assertTrue(members.contains("one of `viaduct`, `tunnel`, `surface`"), members);
    assertTrue(doc.example().orElseThrow().contains("mode = viaduct"), doc.example().get());
  }

  @Test
  void aWordThatIsNoWordOfAChoiceIsExplainedWithTheWordsInDeclarationOrder() {
    String design = "route r { mode = bridge }";
    var finding =
        new Finding.Named(
            Code.CHOICE,
            Cause.UNSUPPORTED_CHOICE,
            new Place.Position("a.ae", 1, design.indexOf("bridge") + 1),
            "mode");

    Explanation explanation = new Explainer(result(design)).explain(finding);

    assertEquals(
        "`mode` of `route r` takes one of `viaduct`, `tunnel`, `surface`,"
            + " but it holds the word `bridge`.",
        explanation.summary());
    assertEquals(
        List.of("Write `mode = ` and one of those words."),
        explanation.steps().stream().map(Explanation.Step::text).toList());
  }
}
