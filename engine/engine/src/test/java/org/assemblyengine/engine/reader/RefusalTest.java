package org.assemblyengine.engine.reader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.NoSuchElementException;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;

/// Pins what a refusal carries into a finding and the refusals that need less than all of it.
class RefusalTest {
  @Test
  void givesTheFindingTheCodeTheCauseTheFileAndTheReasonAsItsName() {
    var refusal =
        new Refusal(
            Cause.NOT_CANONICAL, "the bytes are not canonical", Optional.of("index/manifest.json"));

    assertEquals(
        new Finding.Named(
            Code.INDEX,
            Cause.NOT_CANONICAL,
            new Place.WholeFile("index/manifest.json"),
            "the bytes are not canonical"),
        refusal.finding(Code.INDEX));
  }

  @Test
  void needsTheFileToPlaceAFinding() {
    var unplaced = new Refusal(Cause.PENDING, "pending");

    assertEquals(Optional.empty(), unplaced.file());
    assertThrows(NoSuchElementException.class, () -> unplaced.finding(Code.INDEX));
  }

  @Test
  void saysOnlyItsCauseInWordsWhenGivenNothingElse() {
    assertEquals("entries too large", new Refusal(Cause.ENTRIES_TOO_LARGE).reason());
    assertEquals("entries too large", Abort.because(Cause.ENTRIES_TOO_LARGE).getMessage());
    assertEquals(Cause.ENTRIES_TOO_LARGE, Abort.because(Cause.ENTRIES_TOO_LARGE).refusal().cause());
  }
}
