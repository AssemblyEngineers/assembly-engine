package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;

/// Pins option refusal order through the command-line parser.
class ArgumentRefusalOrderTest {
  @Test
  void aMissingSolveValueLeavesLaterRefusalsInLineOrder() {
    assertCause(UsageCause.MISSING_OPTION, "solve", "--stale", "--snapshot", "--registry", "ab");
    assertCause(
        UsageCause.INVALID_VALUE, "solve", "--stale", "--snapshot", "--registry", "AB", "--bogus");
    assertCause(UsageCause.UNEXPECTED_ARGUMENT, "solve", "--stale", "--snapshot", "--snapshot");
    assertCause(UsageCause.UNEXPECTED_ARGUMENT, "solve", "--snapshot", "--component", "--stale");
  }

  @Test
  void aDashWordAfterAnOptionIsAValueInQueryAndAnOptionInSolve() {
    assertCause(UsageCause.INVALID_VALUE, "query", "--snapshot", "--bogus");
    assertCause(UsageCause.UNKNOWN_OPTION, "solve", "--stale", "--snapshot", "--bogus");
  }

  private static void assertCause(UsageCause expected, String... arguments) {
    var usage = assertInstanceOf(Invocation.Usage.class, Invocation.parse(List.of(arguments)));
    assertEquals(expected.text(), usage.finding().cause().text(), List.of(arguments)::toString);
  }
}
