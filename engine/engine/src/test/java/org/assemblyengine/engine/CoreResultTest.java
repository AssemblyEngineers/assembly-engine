package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Pins the findings the facade presents to its caller.
class CoreResultTest {
  @Test
  void aDeclinedRollbackAndARefusalGiveTheSameFindingAtTheFacade() {
    var declined = new RollbackOutcome.Declined("receipt", RollbackOutcome.Reason.UNKNOWN_RECEIPT);
    var refused = new RollbackOutcome.Refused(declined.findings());

    assertEquals(declined.findings(), refused.findings());
    assertEquals("AE6009", declined.findings().getFirst().code().text());
    assertEquals(new Place.WholeFile("receipts/receipt"), declined.findings().getFirst().place());
  }

  @Test
  void aNamedFindingKeepsItsCodeCausePlaceAndName() {
    var finding =
        new org.assemblyengine.engine.core.Finding.Named(
            Code.ROLLBACK_RECEIPT, Cause.UNKNOWN, new Place.WholeFile("receipts/id"), "id");

    var translated = assertInstanceOf(Finding.Named.class, finding);

    assertEquals("AE6009", translated.code().text());
    assertEquals(Cause.UNKNOWN, translated.cause());
    assertEquals(new Place.WholeFile("receipts/id"), translated.place());
    assertEquals("id", translated.name());
  }

  @ParameterizedTest
  @CsvSource({
    "UNKNOWN_RECEIPT, UNKNOWN",
    "NOT_AN_APPLY, NOT_APPLY",
    "LIVE_APPLY, LIVE_APPLY",
    "OTHER_SERVER, OTHER_SERVER",
    "UNKNOWN_CONTENT, UNKNOWN_CONTENT",
    "NOT_DONE, NOT_DONE",
    "LATER_STAGE, LATER_STAGE",
    "NOT_STAGED, NOT_STAGED",
    "ALREADY_ROLLED_BACK, ROLLED_BACK",
    "CLAIMED, CLAIMED",
    "TOUCHED, TOUCHED",
    "ACCEPTED, ACCEPTED",
    "DEPENDENT, DEPENDENT"
  })
  void declinedRollbackFindingsKeepTheirReasonAndPlacement(String reason, String cause) {
    var declined =
        new RollbackOutcome.Declined("requested", RollbackOutcome.Reason.valueOf(reason), "later");

    var finding = assertInstanceOf(Finding.Named.class, declined.finding());

    assertEquals("AE6009", finding.code().text());
    assertEquals(Cause.valueOf(cause), finding.cause());
    assertEquals(new Place.WholeFile("receipts/later"), finding.place());
    assertEquals("requested", finding.name());
  }
}
