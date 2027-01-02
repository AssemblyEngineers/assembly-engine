package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorQuery.Range;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.Explanation;
import org.assemblyengine.engine.language.explain.Explainer;
import org.junit.jupiter.api.Test;

/// The terminal and editor explain the same captured finding, including its written sites.
class TemplateAdviceConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  TemplateAdviceConformanceTest() throws IOException {}

  @Test
  void firstStepsFollowTheActualCauseAndInput() throws IOException {
    var actual = new ArrayList<String>();
    for (String design : read("diagnostics/written").lines().toList()) {
      var context = context(design, "");
      for (var finding : fixtures.inspect(design, "", "").findings()) {
        if (!finding.code().text().startsWith("AE27")) continue;
        var explanation = context.explain(finding);
        assertEquals(finding.message(), explanation.summary());
        actual.add(finding.code().text() + " | " + explanation.steps().getFirst().text());
      }
    }
    assertEquals(read("diagnostics/advice").lines().toList(), actual);
  }

  @Test
  void valueAndItsRequirementKeepTheirFullRangesAcrossFiles() {
    String design = "glint amber = dot(at = [1, 2])";
    String definition = "template glint dot(at) { points = [$at] }";
    var finding = fixtures.inspect(design, definition, "").findings().getFirst();
    var context = context(design, definition);
    var explanation = context.explain(finding);
    assertEquals(
        "The instance `amber` gives `at` a list, but `dot` needs a position.", finding.message());
    assertEquals(
        new Explanation.Related(new Range("main/design.ae", 23, 29), "Argument"),
        explanation.primary().orElseThrow());
    assertEquals(
        List.of(new Explanation.Related(new Range("main/wash.ae", 35, 38), "Use")),
        explanation.related());
    assertEquals("Write three integers in brackets.", explanation.steps().getFirst().text());
    assertEquals(explanation, new Explainer(sources(design, definition)).explain(finding));
  }

  @Test
  void boxOverflowRetainsBothOperandsAndTheInstanceThatSuppliedTheCorner() {
    String definition =
        "template glint pin(at) { box = { at = $at size = [2, 1, 1] } shade = \"minecraft:stone\" }";
    String design = "glint blue = pin(at = [9223372036854775807, 0, 0])";
    var finding = fixtures.inspect(design, definition, "").findings().getFirst();
    assertEquals(Code.VALUE, finding.code());
    var explanation = context(design, definition).explain(finding);
    assertEquals(
        new Explanation.Related(new Range("main/design.ae", 23, 42), "Box at"),
        explanation.primary().orElseThrow());
    assertEquals(
        List.of(
            new Explanation.Related(new Range("main/design.ae", 6, 10), "Instance"),
            new Explanation.Related(new Range("main/wash.ae", 15, 18), "Definition"),
            new Explanation.Related(new Range("main/design.ae", 13, 16), "Call"),
            new Explanation.Related(new Range("main/wash.ae", 25, 28), "Field"),
            new Explanation.Related(new Range("main/wash.ae", 33, 35), "Field"),
            new Explanation.Related(new Range("main/wash.ae", 38, 41), "Input"),
            new Explanation.Related(new Range("main/wash.ae", 50, 51), "Box size")),
        explanation.related());
  }

  @Test
  void missingPositionAndDefaultUseTheRequiredShape() {
    String definition = "template glint dot(at) { points = [$at] }";
    String design = "glint amber = dot";
    var missing = fixtures.inspect(design, definition, "").findings().getFirst();
    var explanation = context(design, definition).explain(missing);
    assertEquals("The instance `amber` is made from `dot` and needs `at`.", missing.message());
    assertEquals("Give `at` a position in this call.", explanation.steps().getFirst().text());
    assertEquals(
        List.of(new Explanation.Related(new Range("main/wash.ae", 19, 21), "Input")),
        explanation.related());
    String invalid = definition.replace("(at)", "(at = soft)");
    var bad = fixtures.inspect("", invalid, "").findings().getFirst();
    assertEquals("The default for `at` in `dot` must be a position.", bad.message());
    assertEquals(
        "Supply three integers in brackets or remove the default.",
        context("", invalid).explain(bad).steps().getFirst().text());
  }

  @Test
  void closingCallLinksPrecedingCallsInOrder() {
    String design = "template chime first = second\ntemplate chime second = third";
    String definition = "template chime third = first";
    var finding = fixtures.inspect(design, definition, "").findings().getFirst();
    var explanation = context(design, definition).explain(finding);
    assertEquals("`first` uses itself through `second`.", explanation.summary());
    assertEquals(new Range("main/wash.ae", 23, 28), explanation.primary().orElseThrow().range());
    assertEquals(
        List.of(new Range("main/design.ae", 23, 29), new Range("main/design.ae", 54, 59)),
        explanation.related().stream().map(Explanation.Related::range).toList());
  }

  @Test
  void aMissingCaptureKeepsTheInstructionWithoutGuessingRanges() {
    String design = "template template ink(n) { each = $n } template pale = ink";
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = new FindingContext(FindingContext.sources(Map.of())).explain(finding);
    assertEquals("Give `n` a whole number in this call.", explanation.steps().getFirst().text());
    assertEquals(List.of(), explanation.related());
    assertEquals(Optional.empty(), explanation.primary());
  }

  @Test
  void aForwardedConflictMarksTheLaterWrittenReference() {
    String design =
        "template glint tint(n) { weight = $n }\n"
            + "template glint dot(at) = tint(n = $at) { points = [$at] }";
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = context(design, "").explain(finding);
    int start = design.lastIndexOf("$at");
    assertEquals(
        new Range("main/design.ae", start, start + 3), explanation.primary().orElseThrow().range());
    assertEquals(
        List.of(new Explanation.Related(new Range("main/design.ae", 34, 36), "Use")),
        explanation.related());
  }

  @Test
  void defaultsAndArgumentsRequireValidResourceIdsAndExistingFiles() {
    checkReplacement(
        "template glint tint(s) { shade = $s }",
        "glint amber = tint",
        "\"bad id\"",
        "a quoted resource ID with a lowercase namespace, a colon and a lowercase path");
    checkReplacement(
        "template template tint(s) { each = 1 file = $s }",
        "template amber = tint",
        "\"missing.json\"",
        "a quoted path to an existing data file");
    checkReplacement(
        "template glint tint(s) { tone = $s quiet = $s }",
        "glint amber = tint",
        "loud",
        "one of soft");
  }

  @Test
  void aWholeNumberIsRequiredRegardlessOfUseOrder() {
    for (String fields : List.of("pitch = $s count = $s", "count = $s pitch = $s")) {
      checkReplacement(
          "template chime song(s) { pulse low { " + fields + " } }",
          "chime dawn = song",
          "soft",
          "a whole number");
    }
  }

  private void checkReplacement(String definition, String instance, String value, String expected) {
    String call = instance + "(s = " + value + ")";
    var argument = fixtures.inspect(call, definition, "").findings().getFirst();
    assertEquals(
        "Write " + expected + ".",
        context(call, definition).explain(argument).steps().getFirst().text());
    String withDefault = definition.replace("(s)", "(s = " + value + ")");
    var invalid = fixtures.inspect("", withDefault, "").findings().getFirst();
    assertEquals(
        "Supply " + expected + " or remove the default.",
        context("", withDefault).explain(invalid).steps().getFirst().text());
  }

  @Test
  void choiceConflictsLinkOnlyTheUsesThatExcludeTheFinalChoices() {
    String prefix = "template glint tint(s) { tone = $s ";
    String direct = prefix + "quiet = $s bright = $s }";
    assertEquals(List.of(direct.indexOf("$s", prefix.length())), conflictSites(direct));
    String combined = "template glint tint(s) { warm = $s cool = $s tone = $s }";
    assertEquals(
        List.of(combined.indexOf("$s"), combined.indexOf("$s", combined.indexOf("cool"))),
        conflictSites(combined));
  }

  private List<Integer> conflictSites(String design) {
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    assertEquals(Cause.CONFLICT, finding.cause());
    return context(design, "").explain(finding).related().stream()
        .map(place -> place.range().start())
        .toList();
  }

  @Test
  void aWholeListCannotBeSuppliedByOneInput() {
    String design = "template glint dot(at) { weight = $at points = $at }";
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = context(design, "").explain(finding);
    assertEquals("`at` cannot supply a whole record or list.", explanation.summary());
    assertEquals(
        "Write the record or list and use the input for an individual value.",
        explanation.steps().getFirst().text());
  }

  @Test
  void anOverrideLinksTheOriginalAssignmentAndItsOwner() {
    String design = "glint amber = dot { weight = 2 }";
    String definition = "template glint dot { weight = 1 }";
    var finding = fixtures.inspect(design, definition, "").findings().getFirst();
    var explanation = context(design, definition).explain(finding);
    assertEquals("`dot` already sets `weight` for `amber`.", explanation.summary());
    assertEquals(
        List.of(
            new Explanation.Related(new Range("main/wash.ae", 21, 27), "Assignment"),
            new Explanation.Related(new Range("main/wash.ae", 15, 18), "Definition")),
        explanation.related());
  }

  @Test
  void aLimitLinksTheCrossingCallAndItsDefinition() throws IOException {
    String design = TemplateLimitsConformanceTest.total(9999, 1);
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = context(design, "").explain(finding);
    assertEquals(
        "Expanding `group` exceeds the limit of 10,000 units for this instance.",
        explanation.summary());
    assertEquals(
        "Reduce the number of instances or the size of the templates.",
        explanation.steps().getFirst().text());
    assertEquals(
        List.of(new Explanation.Related(new Range("main/design.ae", 15, 20), "Definition")),
        explanation.related());
  }

  @Test
  void ordinaryBlocksRefuseNamedRowsAndFallbackStepsDistinguishBothRowConflicts() {
    String design = "template pale { each = 2 each west {} }";
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = context(design, "").explain(finding);
    assertEquals("This block cannot use `each`.", explanation.summary());
    assertEquals(
        "Use named rows only in a template instance with a unique block name.",
        explanation.steps().getFirst().text());
    var repaired =
        fixtures.inspect(
            "template pale = ink { each west {} }", "template template ink { each = 2 }", "");
    assertEquals(List.of(), repaired.findings());
    assertEquals("main.pale_west", repaired.elements().orElseThrow().getFirst().name());
    var fallback = context("", "");
    assertEquals(
        "Give the row a distinct name.",
        fallback
            .explain(new Finding.Plain(Code.TEMPLATE_ROW, Cause.DUPLICATE_NAME, Place.NONE))
            .steps()
            .getFirst()
            .text());
    assertEquals(
        "Change the row or block name and update references.",
        fallback
            .explain(new Finding.Plain(Code.TEMPLATE_ROW, Cause.DUPLICATE_ELEMENT, Place.NONE))
            .steps()
            .getFirst()
            .text());
  }

  private static FindingContext context(String design, String definition) {
    return new FindingContext(sources(design, definition));
  }

  private static EditorResult sources(String design, String definition) {
    return FindingContext.sources(
        Map.of(
            "main/design.ae", design.getBytes(UTF_8), "main/wash.ae", definition.getBytes(UTF_8)));
  }
}
