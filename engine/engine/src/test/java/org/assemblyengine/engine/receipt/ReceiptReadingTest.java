package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Refusal;
import org.junit.jupiter.api.Test;

/// Pins the contextual refusals of the receipt reader.
class ReceiptReadingTest {
  private static final String PREFIX = "receipts/r-000000000001/";

  @Test
  void placesEveryRefusalAtTheStoreWithTheCauseTheCallerGives() {
    assertEquals(
        new Refusal(Cause.WRONG_FILES, "bad receipt", Optional.of("receipts")),
        ReceiptReading.refusal(Cause.WRONG_FILES, "bad receipt"));
  }

  @Test
  void abortPrefixesTheReasonOnceAndKeepsTheReceiptContext() {
    Abort abort =
        new ReceiptReading.Context(PREFIX).abort(Cause.NOT_CANONICAL, "is not canonical JSON");

    assertEquals(
        new Refusal(Cause.NOT_CANONICAL, PREFIX + "is not canonical JSON", Optional.of("receipts")),
        abort.refusal());
  }

  @Test
  void treePrefixesItsReasonOnceAndKeepsItsReceiptContext() {
    var abort =
        assertThrows(
            Abort.class,
            () ->
                new ReceiptReading.Context(PREFIX)
                    .tree(new JsonObject(Map.of()))
                    .object(List.of("receipt_id"), List.of()));

    assertEquals(
        new Refusal(
            Cause.INVALID_MEMBERS,
            PREFIX + "receipt.json the file must have the member receipt_id",
            Optional.of("receipts")),
        abort.refusal());
  }
}
