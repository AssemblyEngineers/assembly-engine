package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.junit.jupiter.api.Test;

/// Pins the cause that each stage of the plan reader has, which `ae apply` gives a finding when the
/// reader refuses a plan there.
class PlanReadingStageTest {
  @Test
  void eachStageHasItsOwnCause() {
    var causes =
        Map.of(
            PlanReading.Stage.UNKNOWN, Cause.UNKNOWN,
            PlanReading.Stage.FILES, Cause.WRONG_FILES,
            PlanReading.Stage.REPORTS, Cause.INVALID_REPORTS,
            PlanReading.Stage.FINGERPRINTS, Cause.FINGERPRINT_MISMATCH,
            PlanReading.Stage.IDENTITY, Cause.MISNAMED,
            PlanReading.Stage.SCHEMA, Cause.INVALID_MEMBERS,
            PlanReading.Stage.CELLS, Cause.INVALID_CELLS);

    for (PlanReading.Stage stage : PlanReading.Stage.values()) {
      assertEquals(causes.get(stage), stage.cause(), stage.name());
    }

    assertEquals(causes.size(), PlanReading.Stage.values().length);
  }
}
