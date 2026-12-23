package org.assemblyengine.engine.language;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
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
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// A broken read can offer an example for a valid publisher and a fix only for a unique typo.
class ReadCandidateExplanationsTest {
  private static final String READER = "deck reader { after = quary }";
  private static final String FACET = "shapes:frame";
  private static final String COMPONENT = "example.shapes";
  private static final String PATH = "design.ae";
  private static final String SITE =
      """
      site test {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
        uses = ["example.shapes"]
      }
      """;

  @Test
  void theUniqueSpellingFixWinsOverTheFirstCandidateInNameOrder() {
    Explanation explanation = explain("zulu");
    Explanation.Fix fix = explanation.fixes().getFirst();
    int start = READER.indexOf("quary");
    assertEquals(1, explanation.fixes().size());
    assertTrue(fix.preferred());
    assertEquals("Change `quary` to `quarry`", fix.title());
    assertEquals(
        List.of(new Explanation.Edit(new EditorQuery.Range(PATH, start, start + 5), "quarry")),
        fix.edits());
    assertTrue(
        explanation.facts().contains(new Explanation.Fact("candidates", "anchor, quarry, zulu")));
    assertEquals(
        new Explanation.Step(
            "Name an element that can be read instead, such as `quarry` (`pier quarry` in"
                + " `design.ae`); `anchor`, `zulu` also pass this check.",
            Optional.of("deck reader { after = quarry }")),
        explanation.steps().getFirst());
    assertEquals(
        "If you did mean `quary`, it has to be an extension element, whose cells under"
            + " `shapes:frame` this read takes. Change its block type to such a kind.",
        explanation.steps().get(1).text());
  }

  @Test
  void tiedSpellingsOfferTheFirstValidPublisherWithoutAnEdit() {
    Explanation explanation = explain("query");
    assertEquals(List.of(), explanation.fixes());
    assertTrue(
        explanation.facts().contains(new Explanation.Fact("candidates", "anchor, quarry, query")));
    assertEquals(
        new Explanation.Step(
            "Name an element that can be read instead, such as `anchor` (`pier anchor` in"
                + " `design.ae`); `quarry`, `query` also pass this check.",
            Optional.of("deck reader { after = anchor }")),
        explanation.steps().getFirst());
  }

  @Test
  void theSpellingFixOfAnElementNameIsTextThatBindingAccepts() {
    assertFixBinds("ELEMENT", Kinds.Type.ELEMENT, "quary", "quarry");
    assertFixBinds("ELEMENTS", Kinds.Type.ELEMENTS, "[anchor, quary]", "[anchor, quarry]");
  }

  // Binds the design that the fix and the step's example each leave, against the same member type.
  private static void assertFixBinds(String type, Kinds.Type bound, String written, String fixed) {
    String design = "deck reader { after = " + written + " }\npier quarry {}\npier anchor {}\n";
    Explanation explanation = explain(design, type);

    Explanation.Edit edit = explanation.fixes().getFirst().edits().getFirst();
    String applied =
        design.substring(0, edit.range().start())
            + edit.text()
            + design.substring(edit.range().end());
    Kinds kinds =
        TestSites.kinds(
            Map.of(COMPONENT, Map.of("deck", Map.of("after", bound), "pier", Map.of())));
    var files =
        Map.of(
            "site.ae",
            SITE.getBytes(StandardCharsets.UTF_8),
            PATH,
            applied.getBytes(StandardCharsets.UTF_8));
    assertEquals(List.of(), TestSites.check(files, kinds));
    assertEquals(design.replace(written, fixed), applied);
    assertEquals(
        Optional.of("deck reader { after = " + fixed + " }"),
        explanation.steps().getFirst().example());
  }

  private static Explanation explain(String otherPublisher) {
    String design = READER + "\npier " + otherPublisher + " {}\npier quarry {}\npier anchor {}\n";
    return explain(design, "ELEMENT");
  }

  private static Explanation explain(String design, String type) {
    var deck =
        kind(
            "deck",
            Map.of("after", type),
            List.of(new EditorResult.KindRead("after", EditorResult.ReadKind.FACET, FACET)));
    var pier = kind("pier", Map.of(), List.of());
    var unselected = new EditorResult.Stored.Unselected();
    var result =
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae",
                source("site test { uses = [\"example.shapes\"] }"),
                PATH,
                source(design)),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(deck, pier), Map.of(), List.of())),
            Optional.empty(),
            new EditorResult.Status(unselected, unselected, List.of()));
    var finding =
        new Finding.Named(
            Code.LOWERING, Cause.UNKNOWN_READ, new Place.Position(PATH, 1, 6), "reader");
    return new Explainer(result).explain(finding);
  }

  private static EditorResult.Kind kind(
      String name, Map<String, String> members, List<EditorResult.KindRead> reads) {
    return new EditorResult.Kind(
        COMPONENT, name, members, List.of(), reads, Optional.empty(), Set.of(), Map.of(), Map.of());
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }
}
