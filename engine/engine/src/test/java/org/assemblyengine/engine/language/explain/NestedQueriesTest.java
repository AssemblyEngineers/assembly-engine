package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.junit.jupiter.api.Test;

/// Completion and hover use the nearest declared block, even before its closing brace.
class NestedQueriesTest {
  private static final String PATH = "design.ae";
  private static final String SITE = "site sample { uses = [\"example.pulses\"] }";
  private static final Name PULSE = new Name("pulse");
  private static final NestedBlock ROOT =
      new NestedBlock(
          new Name("sequence"),
          new Name("steps"),
          PULSE,
          new Name("key"),
          true,
          Map.of(PULSE, new Name("parent")));
  private static final NestedBlock LEAF =
      new NestedBlock(
          new Name("sequence"),
          new Name("steps"),
          new Name("chime"),
          new Name("key"),
          false,
          Map.of(PULSE, new Name("parent")));
  private static final EditorResult.Kind KIND =
      new EditorResult.Kind(
          "example.pulses",
          "sequence",
          Map.of("steps", "RECORDS"),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of(),
          Map.of(),
          Map.of(
              "steps",
              List.of(
                  new EditorResult.Field(
                      "key",
                      "NAME",
                      false,
                      List.of(),
                      Optional.of(
                          new EditorResult.LocalNames("tempo", EditorResult.NameUse.DEFINES))),
                  new EditorResult.Field(
                      "parent",
                      "NAME",
                      true,
                      List.of(),
                      Optional.of(
                          new EditorResult.LocalNames("tempo", EditorResult.NameUse.REFERS))),
                  new EditorResult.Field("beats", "INTEGER", false, List.of()),
                  new EditorResult.Field("tone", "CHOICE", true, List.of("soft", "bright")))),
          Optional.empty(),
          Map.of(),
          EditorResult.Presentation.EMPTY,
          Map.of(),
          Set.of(),
          Optional.empty(),
          Optional.empty(),
          List.of(ROOT, LEAF));

  private static EditorQueries queries(String text) {
    return queries(text, KIND);
  }

  private static EditorQueries queries(String text, EditorResult.Kind kind) {
    return new EditorQueries(
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae",
                new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                PATH,
                new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(kind), Map.of(), List.of())),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of())));
  }

  private static List<String> labels(String source) {
    return queries(source).completion(PATH, source.length()).stream()
        .map(EditorQuery.Completion::label)
        .toList();
  }

  @Test
  void offersOnlyAvailableFieldsAndPermittedWordsAtEachDepth() {
    String outer = "sequence dawn { ";
    assertEquals(List.of("pulse", "steps"), labels(outer));
    assertEquals(List.of("pulse"), labels(outer + "pulse high { beats = 1 } "));
    String pulse = outer + "pulse high { beats = 3 ";
    assertEquals(List.of("parent", "tone", "pulse", "chime"), labels(pulse));
    assertEquals(List.of("beats", "tone"), labels(pulse + "chime echo { "));
    assertEquals(List.of("soft", "bright"), labels(pulse + "chime echo { tone = "));
    assertEquals(List.of("dawn_high"), labels(outer + "pulse high { parent = "));
  }

  @Test
  void completesAChildWordInItsParentBody() {
    String source = "sequence dawn { pulse high { chime echo {} } }";
    int offset = source.indexOf("chime") + 2;
    assertEquals(
        List.of("chime"),
        queries(source).completion(PATH, offset).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  @Test
  void keepsUndeclaredChildrenInsideAQualifiedElement() {
    String source = "sequence song.dawn { sequence hidden {} }";
    assertEquals(
        List.of("song.dawn"),
        queries(source).symbols(PATH).stream().map(EditorQuery.Symbol::name).toList());
  }

  @Test
  void hidesListsSuppliedByDescendantsOfAnotherList() {
    var chime =
        new NestedBlock(
            new Name("sequence"),
            new Name("tones"),
            new Name("chime"),
            new Name("key"),
            false,
            Map.of(PULSE, new Name("parent")));
    var fields = KIND.fields().get("steps");
    var kind =
        new EditorResult.Kind(
            "example.pulses",
            "sequence",
            Map.of("steps", "RECORDS", "tones", "RECORDS"),
            List.of(),
            List.of(),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of("steps", fields, "tones", fields),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of(),
            Set.of(),
            Optional.empty(),
            Optional.empty(),
            List.of(ROOT, chime));
    String source = "sequence dawn { pulse high { chime soft {} } ";
    assertEquals(
        List.of("pulse"),
        queries(source, kind).completion(PATH, source.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  @Test
  void recognizesNestedHeadersAndFieldsWithoutDeclaringElements() {
    String source = "sequence dawn { pulse high { beats = 4 chime echo { beats = 1 } } }";
    var queries = queries(source);
    assertEquals(1, queries.symbols(PATH).size());
    for (String word : List.of("pulse", "high", "chime", "echo", "beats")) {
      int start = source.lastIndexOf(word);
      var hover = queries.hover(PATH, start).orElseThrow();
      assertEquals(new EditorQuery.Range(PATH, start, start + word.length()), hover.range());
    }
    assertTrue(
        queries
            .hover(PATH, source.indexOf("echo"))
            .orElseThrow()
            .doc()
            .summary()
            .contains("dawn_high_echo"));
    assertEquals(1, queries("sequence dawn { sequence hidden {} }").symbols(PATH).size());
  }
}
