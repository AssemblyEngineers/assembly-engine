package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.TemplateBindingConformanceTest.range;
import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.SourceRange;
import org.junit.jupiter.api.Test;

/// Check expansion limits before materializing the generated rows.
class TemplateLimitsConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  TemplateLimitsConformanceTest() throws IOException {}

  private static String records(int count) {
    return "{ count = 1 },\n".repeat(count - 1) + "{ count = 1 }";
  }

  static String total(int rows, int calls) throws IOException {
    String text = read("limits/total").replace("{ count = 1 }", records(rows));
    String instance = text.lines().toList().getLast();
    var design = new StringBuilder(text.substring(0, text.lastIndexOf(instance)));
    for (int i = 1; i <= calls; i++) {
      design.append(instance.replace("sample", "sample_" + i)).append('\n');
    }
    return design.toString();
  }

  private static List<SourceRange> limit(Outcome<?> result) {
    if (!(result instanceof Outcome.Refused<?> failure))
      throw new AssertionError("Expected AE2708");
    assertEquals(1, failure.findings().size());
    var finding = failure.findings().getFirst();
    assertEquals("AE2708 limit", finding.code().text() + " " + finding.cause().text());
    return finding.marks().stream().map(mark -> mark.range()).toList();
  }

  @Test
  void compileTotalIncludesUnusedDefinitionsAndEveryCopy() throws IOException {
    assertInstanceOf(Outcome.Done.class, fixtures.bind(total(4998, 19)));
    var refusal = fixtures.bind(total(4998, 20));
    assertEquals(List.of(range(5023, 19, 24), range(1, 16, 21)), limit(refusal));
    TemplateBindingConformanceTest.checkFindings(
        total(4998, 20), refusal, List.of(read("limits/findings").lines().toList().getFirst()));
  }

  @Test
  void trialLimitUsesTheSamePreflight() throws IOException {
    assertEquals(new Outcome.Done<>(1_000_000), fixtures.preflight(total(4998, 199), 1_000_000));
    var refusal = fixtures.preflight(total(4998, 200), 1_000_000);
    assertEquals(List.of(range(5203, 20, 25), range(1, 16, 21)), limit(refusal));
    TemplateBindingConformanceTest.checkFindings(
        total(4998, 200), refusal, List.of(read("limits/findings").lines().toList().getLast()));
  }

  @Test
  void nestedWorkReportsTheInnerCallCrossingTheLimit() {
    var design = new StringBuilder("template pulse note { count = 1 }\nchime dawn {\n");
    for (int i = 0; i < 4999; i++) design.append("pulse q_").append(i).append(" = note\n");
    design.append("pulse outer = note { pulse inner = note }\n}");
    assertEquals(
        List.of(range(5002, 36, 40), range(1, 16, 20)), limit(fixtures.bind(design.toString())));
  }

  @Test
  void workAndRowsHaveIndependentBoundaries() throws IOException {
    assertInstanceOf(Outcome.Done.class, fixtures.bind(total(9998, 1)));
    assertEquals(range(10005, 18, 23), limit(fixtures.bind(total(9999, 1))).getFirst());
    String design =
        "template pulse note { count = 1 }\n" + "chime dawn { marks = [%s] pulse high = note }";
    var allowed = fixtures.bind(design.formatted(records(9999)));
    assertInstanceOf(Outcome.Done.class, allowed, allowed.toString());
    assertEquals(
        range(1, 16, 20), limit(fixtures.bind(design.formatted(records(10000)))).getLast());
  }

  @Test
  void aLongChainOfEmptyBodiesStillCostsVisits() {
    var design = new StringBuilder("template template spare_1 { each = 1 }\n");
    for (int i = 2; i <= 10000; i++) {
      design
          .append("template template spare_")
          .append(i)
          .append(" = spare_")
          .append(i - 1)
          .append('\n');
    }
    design.append("template pale = spare_10000");
    assertEquals(447, limit(fixtures.bind(design.toString())).getFirst().start().line());
  }

  @Test
  void branchingDefinitionsAreCountedEvenWithoutAnInstance() throws IOException {
    var lines = read("limits/branch").lines().toList();
    var design = new StringBuilder(lines.getFirst()).append('\n');
    String branch = String.join("\n", lines.subList(1, 6));
    for (int i = 1; i <= 40; i++) {
      design
          .append(
              branch
                  .replace("branch", "branch_" + i)
                  .replace("leaf", i == 1 ? "leaf" : "branch_" + (i - 1)))
          .append('\n');
    }
    var unused = limit(fixtures.bind(design.toString()));
    assertTrue(unused.getFirst().start().line() < 202);
    assertEquals(unused, limit(fixtures.bind(design + "chime dawn { pulse root = branch_40 }")));
  }

  @Test
  void expandedDepthIncludesTheElementBody() {
    assertInstanceOf(Outcome.Done.class, fixtures.bind(depth(64)));
    assertEquals(2, limit(fixtures.bind(depth(65))).size());
  }

  private static String depth(int depth) {
    String node = "pulse high { count = 1 ";
    return "template pulse base { count = 1 "
        + node.repeat(30)
        + "}".repeat(31)
        + "\n"
        + "template pulse upper { count = 1 "
        + node.repeat(depth - 33)
        + "pulse low = base "
        + "}".repeat(depth - 32)
        + "\nchime dawn { pulse root = upper }";
  }
}
