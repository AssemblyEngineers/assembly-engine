package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.junit.jupiter.api.Test;

/// Pins nonempty findings for refused operations and permits empty partial-progress findings.
class OutcomeRefusalTest {
  @Test
  void eachRefusalConstructorRejectsEmptyFindings() {
    assertThrows(IllegalArgumentException.class, () -> new Outcome.Refused<>(List.of()));
    assertThrows(IllegalArgumentException.class, () -> new ApplyOutcome.Refused(List.of()));
    assertThrows(IllegalArgumentException.class, () -> new RollbackOutcome.Refused(List.of()));
    assertThrows(IllegalArgumentException.class, () -> new RenderOutcome.Refused(List.of()));
  }

  @Test
  void nonemptyRefusalsKeepFindingOrderAndSnapshotTheirInput() {
    var first = finding(Cause.MISSING_COMMAND);
    var second = finding(Cause.UNKNOWN_COMMAND);
    var input = new ArrayList<>(List.of(first, second));

    var outcome = new Outcome.Refused<String>(input);
    var apply = new ApplyOutcome.Refused(input);
    var rollback = new RollbackOutcome.Refused(input);
    var render = new RenderOutcome.Refused(input);
    input.clear();

    assertEquals(List.of(first, second), outcome.findings());
    assertEquals(List.of(first, second), apply.findings());
    assertEquals(List.of(first, second), rollback.findings());
    assertEquals(List.of(first, second), render.findings());
  }

  @Test
  void partialProgressCanHaveNoFindingsWhenEveryStageIsComplete() {
    var applied =
        new ApplyOutcome.Staged(
            "p-0000000000000000",
            List.of(new ApplyOutcome.Sent(0, "r", "receipts/r", 1)),
            List.of());
    var rolledBack =
        new RollbackOutcome.StagesRolledBack(
            List.of(new RollbackOutcome.StageRolledBack(0, "r", "a", "receipts/r", 1)), List.of());

    assertTrue(applied.findings().isEmpty());
    assertTrue(rolledBack.findings().isEmpty());
  }

  private static Finding finding(Cause cause) {
    return new Finding.Plain(Code.COMMAND_LINE, cause, Place.NONE);
  }
}
