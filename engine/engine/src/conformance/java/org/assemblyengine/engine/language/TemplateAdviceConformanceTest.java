package org.assemblyengine.engine.language;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
        "The instance `amber` gives `at` a list, but `dot` needs a position.",
        finding.message());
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
    assertEquals(java.util.Optional.empty(), explanation.primary());
  }

  @Test
  void namedRowsAreReservedAndFallbackStepsDistinguishBothRowConflicts() throws IOException {
    String design = read("named/elements/written");
    var finding = fixtures.inspect(design, "", "").findings().getFirst();
    var explanation = context(design, "").explain(finding);
    assertEquals("This block cannot use `each`.", explanation.summary());
    assertEquals(
        "Use named rows only in a template instance with a unique block name.",
        explanation.steps().getFirst().text());
    var fallback = context("", "");
    assertEquals(
        "Give the row a distinct name.",
        fallback
            .explain(new Finding.Plain(Code.TEMPLATE_ROW, Cause.DUPLICATE_NAME, Place.NONE))
            .steps().getFirst().text());
    assertEquals(
        "Change the row or block name and update references.",
        fallback
            .explain(new Finding.Plain(Code.TEMPLATE_ROW, Cause.DUPLICATE_ELEMENT, Place.NONE))
            .steps().getFirst().text());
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
