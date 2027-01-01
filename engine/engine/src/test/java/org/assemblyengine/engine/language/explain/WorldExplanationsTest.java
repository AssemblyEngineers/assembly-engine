package org.assemblyengine.engine.language.explain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The two headers have different responsibilities and different edit destinations.
class WorldExplanationsTest {
  private static final String WORLD = "world hall { format = 2 language = 1 uses = [] }";
  private static final String ASSEMBLY =
      "assembly bay { dimension = \"minecraft:overworld\" "
          + "bounds = { min = [0,0,0] max = [15,15,15] } }";
  private static final String DESIGN = "bay/part.ae";

  @Test
  void componentFixInsertsTheIdIntoTheWorldHeader() {
    var finding =
        new Finding.Named(
            Code.BLOCK_TYPE, Cause.NOT_ACCEPTED, new Place.Position(DESIGN, 1, 1), "post");
    var explanation = world(WORLD, "post pillar {}", List.of(), List.of()).explain(finding);

    assertTrue(explanation.steps().getFirst().text().contains("`world.ae`"));
    var edit = explanation.fixes().getFirst().edits().getFirst();
    int close = WORLD.indexOf(']');
    assertEquals(new EditorQuery.Range("world.ae", close, close), edit.range());
    assertEquals("\"fixture.posts\"", edit.text());
  }

  @Test
  void aComponentUsedButNotLockedIsAddedByCommand() {
    String header = WORLD.replace("uses = []", "uses = [\"sample.chime\"]");
    int column = header.indexOf("\"sample.chime\"") + 1;
    var finding =
        new Finding.Named(
            Code.USES, Cause.NOT_LOCKED, new Place.Position("world.ae", 1, column), "sample.chime");

    var explanation = world(header, "", List.of(), List.of()).explain(finding);

    assertEquals(
        "Lock the component: run `ae component add --file <sample.chime.jar>` with its jar, or"
            + " `ae component add sample.chime --distribution <file>`. If you did not mean to use"
            + " it, remove it from `uses`.",
        explanation.steps().getFirst().text());
  }

  @Test
  void boundsAdviceNamesTheAssemblyHeaderAndTheOutsideAxis() {
    var finding =
        new Finding.Plain(
            Code.OUTSIDE_BOUNDS, Cause.OUTSIDE_BOUNDS, new Place.Position(DESIGN, 1, 7));
    var explanation = explain("cells floor { box = { min = [0,0,0] max = [20,0,0] } }", finding);

    assertTrue(explanation.summary().contains("x: it covers 0 to 20, the assembly 0 to 15"));
    assertTrue(explanation.steps().getFirst().text().contains("`bay/assembly.ae`"));
  }

  @Test
  void aWorldReadUsesTheDeclaredTargetAndExcludesItsReadersFromCandidates() {
    String design =
        """
        post bust { on = floor }
        post bay.echo { on = bust }
        cells bay.floor {}
        post podium {}
        """;
    var failed = lowering(Cause.UNKNOWN_READ, 1, "bay.bust");
    var dependent = lowering(Cause.DEPENDENCY, 2, "bay.echo");
    var explainer = world(design, List.of(failed, dependent), List.of());

    Explanation read = explainer.explain(failed);
    assertTrue(read.summary().contains("is a `cells` block"));
    assertTrue(read.facts().contains(new Explanation.Fact("member", "on")));
    assertTrue(read.facts().contains(new Explanation.Fact("candidates", "bay.podium")));
    assertEquals(
        List.of(new EditorQuery.Range(DESIGN, 17, 22), new EditorQuery.Range(DESIGN, 59, 68)),
        read.related().stream().map(Explanation.Related::range).toList());
    assertEquals("post bust { on = podium }", read.steps().getFirst().example().orElseThrow());

    Explanation dependency = explainer.explain(dependent);
    assertEquals(Optional.of(failed), dependency.root());
    assertTrue(dependency.facts().contains(new Explanation.Fact("depends_on", "bay.bust")));
    assertTrue(dependency.steps().getFirst().text().contains("bay.bust"));
  }

  @Test
  void aQualifiedReadDoesNotMatchTheSameNameInAnotherAssembly() {
    String design = "post bust { on = other.base }\npost base {}";
    var finding = lowering(Cause.UNKNOWN_READ, 1, "bay.bust");
    Explanation read = explain(design, finding);

    assertEquals(1, read.related().size());
    assertTrue(read.facts().contains(new Explanation.Fact("target", "other.base")));
  }

  @ParameterizedTest
  @ValueSource(strings = {"ab", "bay.ab"})
  void onlyTheLocalSpellingCountsTowardTheDistanceForAnEdit(String written) {
    String design = "post bust { on = " + written + " }\npost bay.xy {}";
    Explanation read = explain(design, lowering(Cause.UNKNOWN_READ, 1, "bay.bust"));
    assertTrue(read.facts().contains(new Explanation.Fact("target", "bay.ab")));
    assertTrue(read.facts().contains(new Explanation.Fact("candidates", "bay.xy")));
    assertTrue(read.fixes().isEmpty());

    Explanation close =
        explain(design.replace("xy", "ax"), lowering(Cause.UNKNOWN_READ, 1, "bay.bust"));
    assertTrue(close.fixes().getFirst().preferred());
    assertEquals("bay.ax", close.fixes().getFirst().edits().getFirst().text());
    assertEquals(2, close.related().size());
    var definition = close.related().getLast().range();
    assertEquals(
        "bay.ax", design.replace("xy", "ax").substring(definition.start(), definition.end()));
    Explanation tied =
        explain(
            design.replace("xy", "ax") + "\npost bay.ay {}",
            lowering(Cause.UNKNOWN_READ, 1, "bay.bust"));
    assertEquals(1, tied.related().size());
    assertTrue(tied.fixes().isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing", "bay.missing", "ab", "bay.ab"})
  void unknownElementFactsUseTheIdentityAndQuotesUseTheWrittenName(String written) {
    String identity = written.contains(".") ? written : "bay." + written;
    String design = "protection guard { allows = [" + written + "] }\npost xy {}";
    var protection =
        new Finding.Named(
            Code.PROTECTION,
            Cause.UNKNOWN_ELEMENT,
            new Place.Position(DESIGN, 1, design.indexOf(written) + 1),
            "guard");
    Explanation allowance = explain(design, protection);
    assertTrue(allowance.facts().contains(new Explanation.Fact("element", identity)));
    assertTrue(allowance.summary().contains("`protection guard` lets `" + written + "`"));
    assertTrue(allowance.fixes().isEmpty());

    for (Code code : List.of(Code.OWNS, Code.DOWNGRADE)) {
      String block = code == Code.OWNS ? "owns" : "downgrade";
      var finding =
          new Finding.Named(
              code,
              Cause.UNKNOWN_ELEMENT,
              new Place.Position(DESIGN, 1, block.length() + 2),
              identity.substring("bay.".length()));
      Explanation named = explain(block + " " + written + " {}\npost xy {}", finding);
      assertTrue(named.facts().contains(new Explanation.Fact("name", identity)));
      assertTrue(named.summary().contains("`" + block + " " + written + "`"));
      assertFalse(named.fixes().stream().anyMatch(Explanation.Fix::preferred));
    }
  }

  @Test
  void aWorldRefusalKeepsTheComponentsReasonAndTheWrittenMembers() {
    var finding =
        new Finding.Named(
            Code.LOWERING,
            Cause.REFUSED,
            new Place.Position(DESIGN, 1, 6),
            "bay.bomb",
            FindingCells.NONE,
            "Check bay.bomb and bomb.");
    Explanation explanation = explain("post bomb { on = bay.base }", finding);
    assertEquals(finding.message(), explanation.summary());
    assertTrue(explanation.facts().contains(new Explanation.Fact("component", "fixture.posts")));
    assertTrue(explanation.facts().contains(new Explanation.Fact("kind", "post")));
    assertTrue(explanation.facts().contains(new Explanation.Fact("members", "`on = bay.base`")));
  }

  @Test
  void aSettingIsARootOnlyIfTheWorldElementDidNotKeepItsCells() {
    String design = "post base {}\npost top { on = base }";
    var at = new Place.Position(DESIGN, 1, 6);
    var setting = new Finding.Named(Code.SETTING, Cause.MISSING_SETTING, at, "height");
    var dependent = lowering(Cause.DEPENDENCY, 2, "bay.top");
    var lowered =
        new EditorResult.Element(
            "bay.base",
            "post",
            "fixture.posts",
            at,
            at,
            at,
            at,
            Optional.empty(),
            Optional.of(List.of()));

    assertEquals(
        Optional.of(setting), world(design, List.of(setting), List.of()).explain(dependent).root());
    assertEquals(
        Optional.empty(),
        world(design, List.of(setting), List.of(lowered)).explain(dependent).root());
  }

  private static Finding lowering(Cause cause, int line, String name) {
    return new Finding.Named(Code.LOWERING, cause, new Place.Position(DESIGN, line, 6), name);
  }

  private static Explanation explain(String design, Finding finding) {
    return world(design, List.of(), List.of()).explain(finding);
  }

  private static Explainer world(
      String design, List<Finding> findings, List<EditorResult.Element> elements) {
    String header = WORLD.replace("uses = []", "uses = [\"fixture.posts\"]");
    return world(header, design, findings, elements);
  }

  private static Explainer world(
      String header, String design, List<Finding> findings, List<EditorResult.Element> elements) {
    var post =
        new EditorResult.Kind(
            "fixture.posts",
            "post",
            Map.of("on", "ELEMENT"),
            List.of(),
            List.of(new EditorResult.KindRead("on", EditorResult.ReadKind.DIGEST, "")),
            Optional.empty(),
            Set.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            EditorResult.Presentation.EMPTY,
            Map.of());
    var unselected = new EditorResult.Stored.Unselected();
    var result =
        new EditorResult(
            findings.stream()
                .map(f -> new EditorResult.Diagnostic(f, Finding.Standing.ERROR))
                .toList(),
            Map.of(
                "world.ae",
                source(header),
                "bay/assembly.ae",
                source(ASSEMBLY),
                DESIGN,
                source(design)),
            List.of(),
            Optional.empty(),
            Optional.of(new EditorResult.Metadata(List.of(post), Map.of(), List.of())),
            Optional.of(new EditorResult.Bound(List.of(), elements)),
            new EditorResult.Status(unselected, unselected, List.of()));
    return new Explainer(result);
  }

  private static EditorResult.Source source(String text) {
    return new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8));
  }
}
