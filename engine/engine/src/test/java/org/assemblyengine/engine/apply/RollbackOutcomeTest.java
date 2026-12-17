package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins the finding each reason a rollback is declined raises: its cause, its name and its place.
class RollbackOutcomeTest {
  @Test
  void eachReasonIsAnAE6009WithItsCauseNamedByTheReceiptAndPlacedAtItsDirectory() {
    Map<Reason, Cause> causes =
        Map.ofEntries(
            Map.entry(Reason.ACCEPTED, Cause.ACCEPTED),
            Map.entry(Reason.UNKNOWN_RECEIPT, Cause.UNKNOWN),
            Map.entry(Reason.NOT_AN_APPLY, Cause.NOT_APPLY),
            Map.entry(Reason.LIVE_APPLY, Cause.LIVE_APPLY),
            Map.entry(Reason.OTHER_SERVER, Cause.OTHER_SERVER),
            Map.entry(Reason.UNKNOWN_CONTENT, Cause.UNKNOWN_CONTENT),
            Map.entry(Reason.NOT_DONE, Cause.NOT_DONE),
            Map.entry(Reason.ALREADY_ROLLED_BACK, Cause.ROLLED_BACK),
            Map.entry(Reason.CLAIMED, Cause.CLAIMED),
            Map.entry(Reason.TOUCHED, Cause.TOUCHED),
            Map.entry(Reason.DEPENDENT, Cause.DEPENDENT),
            Map.entry(Reason.LATER_STAGE, Cause.LATER_STAGE),
            Map.entry(Reason.NOT_STAGED, Cause.NOT_STAGED));

    for (Reason reason : Reason.values()) {
      Finding finding = new RollbackOutcome.Declined("r-000000000002", reason).finding();

      assertEquals(Code.ROLLBACK_RECEIPT, finding.code(), reason.name());
      assertEquals(causes.get(reason), finding.cause(), reason.name());
      assertEquals(new Place.WholeFile("receipts/r-000000000002"), finding.place(), reason.name());
      assertEquals(
          "The receipt r-000000000002 cannot be rolled back: " + causes.get(reason).text() + ".",
          finding.message(),
          reason.name());
    }
  }

  @Test
  void aDeclinedRollbackGivesItsFindingAsTheOnlyOne() {
    var declined = new RollbackOutcome.Declined("r-000000000002", Reason.LATER_STAGE);

    assertEquals(List.of(declined.finding()), declined.findings());
  }

  @Test
  void aDependentFindingNamesTheReceiptAskedForAndIsPlacedAtTheLaterReceipt() {
    Finding finding =
        new RollbackOutcome.Declined("r-000000000001", Reason.DEPENDENT, "r-000000000003")
            .finding();

    assertEquals(Code.ROLLBACK_RECEIPT, finding.code());
    assertEquals(Cause.DEPENDENT, finding.cause());
    assertEquals(new Place.WholeFile("receipts/r-000000000003"), finding.place());
    assertEquals("The receipt r-000000000001 cannot be rolled back: dependent.", finding.message());
  }
}
