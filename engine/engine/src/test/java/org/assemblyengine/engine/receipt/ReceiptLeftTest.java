package org.assemblyengine.engine.receipt;

import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.PLAN;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.SERVER;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.done;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.editReceipt;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a rollback receipt's `left` holds and how a reader holds it to the receipt it names.
class ReceiptLeftTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TempDir Path site;

  // A unit of the cells at x 0 and 1, and a unit of the cell at x 2.
  private static TransactionRequest twoUnits(String id) {
    var first =
        List.of(
            new Cell(new Position(0, 0, 0), AIR, STONE),
            new Cell(new Position(1, 0, 0), AIR, STONE));
    var second = List.of(new Cell(new Position(2, 0, 0), AIR, STONE));

    return new TransactionRequest(
        PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(first, second));
  }

  private StoredReceipt applied(ReceiptStore store) throws IOException {
    StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), ReceiptLeftTest::twoUnits);

    return store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
  }

  private static LeftCell left(long x, LeftCause cause) {
    return new LeftCell(x, 0, 0, cause);
  }

  private static ReceiptStore.RollbackExtras extras(LeftCell... cells) {
    return new ReceiptStore.RollbackExtras(
        List.of(cells),
        new ReceiptStore.Review(Optional.of("the record".getBytes(StandardCharsets.UTF_8))));
  }

  @Test
  void aRollbackThatLeavesAUnitSendsTheOthersAndTheReaderAcceptsIt() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    StoredReceipt rollback =
        store.prepareRollback(
            applied, SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));

    assertEquals(
        List.of(
            List.of(
                new Cell(new Position(1, 0, 0), STONE, AIR),
                new Cell(new Position(0, 0, 0), STONE, AIR))),
        store.request(rollback).units());
    assertEquals(
        new StoredReceipt.Kind.Rollback(applied.id(), List.of(left(2, LeftCause.CHANGED))),
        rollback.kind());
    // The reader gives the member back as it was written.
    assertEquals(
        rollback.kind(),
        ((Reading.Accepted<List<StoredReceipt>>) store.read()).value().get(1).kind());
  }

  @Test
  void aRollbackReceiptKeepsTheRecordAsReviewJson() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    StoredReceipt rollback =
        store.prepareRollback(
            applied, SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));

    assertEquals(
        "the record",
        Files.readString(
            site.resolve("receipts").resolve(rollback.id()).resolve("review.json"),
            StandardCharsets.UTF_8));
    assertTrue(store.holdsReview(rollback));
    assertFalse(store.holdsReview(applied));
  }

  @Test
  void aRollbackThatLeavesEveryCellHasNoRequestAndTheDimensionOfTheNamedRequest()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    StoredReceipt rollback =
        store.prepareUnsentRollback(
            applied,
            SERVER,
            extras(
                left(0, LeftCause.UNIT), left(1, LeftCause.CHANGED), left(2, LeftCause.SUPPORT)));

    assertEquals(new StoredReceipt.Request.Unsent("minecraft:overworld"), rollback.request());
    assertFalse(
        Files.exists(site.resolve("receipts").resolve(rollback.id()).resolve("request.json")));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void aReaderRefusesLeftOutOfOrder() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(
        applied(store), SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));
    edit(
        "\"left\":[{\"at\":[2,0,0],\"cause\":\"changed\"}]",
        "\"left\":[{\"at\":[2,0,0],\"cause\":\"changed\"},{\"at\":[1,0,0],\"cause\":\"changed\"}]");

    assertEquals(
        inconsistent("left is not in ascending order of y, then z, then x"), refusal(store));
  }

  @Test
  void aReaderRefusesAPositionNoCellOfTheNamedRequestHolds() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(
        applied(store), SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));
    edit("\"at\":[2,0,0]", "\"at\":[9,0,0]");

    assertEquals(
        inconsistent("left holds a position that is no cell of the request of r-000000000001"),
        refusal(store));
  }

  @Test
  void aReaderRefusesPartOfAUnit() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(
        applied(store), SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));
    edit("\"at\":[2,0,0]", "\"at\":[1,0,0]");

    assertEquals(
        inconsistent("left holds part of a unit of the request of r-000000000001"), refusal(store));
  }

  @Test
  void aReaderRefusesARequestThatStillSendsACellLeft() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(applied(store), SERVER, 1729000, Map.of());
    edit("\"plan_id\"", "\"left\":[{\"at\":[2,0,0],\"cause\":\"changed\"}],\"plan_id\"");

    assertEquals(
        inconsistent(
            "units are not the units of the request of r-000000000001 in the order a rollback sends"),
        refusal(store));
  }

  @Test
  void aReaderRefusesARequestWhenLeftHoldsEveryCell() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(applied(store), SERVER, 1729000, Map.of());
    edit(
        "\"plan_id\"",
        "\"left\":[{\"at\":[0,0,0],\"cause\":\"unit\"},{\"at\":[1,0,0],\"cause\":\"unit\"},"
            + "{\"at\":[2,0,0],\"cause\":\"changed\"}],\"plan_id\"");

    assertEquals(
        inconsistent(
            "it has a request, and left holds every cell of the request of r-000000000001"),
        refusal(store));
  }

  @Test
  void aReaderRefusesARollbackWithNoRequestInAnotherDimensionThanTheNamedRequest()
      throws IOException {
    var store = new ReceiptStore(site);
    store.prepareUnsentRollback(
        applied(store),
        SERVER,
        extras(left(0, LeftCause.UNIT), left(1, LeftCause.CHANGED), left(2, LeftCause.SUPPORT)));
    edit("\"dimension\":\"minecraft:overworld\"", "\"dimension\":\"minecraft:the_nether\"");

    assertEquals(
        inconsistent("dimension is not the dimension of r-000000000001, the receipt it rolls back"),
        refusal(store));
  }

  @Test
  void aReaderRefusesACauseTheSchemaDoesNotGive() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(
        applied(store), SERVER, 1729000, Map.of(), extras(left(2, LeftCause.CHANGED)));
    edit("\"cause\":\"changed\"", "\"cause\":\"griefed\"");

    assertEquals(Cause.INVALID_MEMBERS, refusal(store).cause());
  }

  @Test
  void aReaderRefusesLeftOnAnApplyReceipt() throws IOException {
    var store = new ReceiptStore(site);
    applied(store);
    editReceipt(
        site,
        "r-000000000001",
        "\"plan_id\"",
        "\"left\":[{\"at\":[2,0,0],\"cause\":\"changed\"}],\"plan_id\"");

    assertEquals(Cause.INVALID_MEMBERS, refusal(store).cause());
  }

  // The refusal of an inconsistency found at the rollback receipt, which the reason names and the
  // finding places at the store.
  private static Refusal inconsistent(String reason) {
    return new Refusal(
        Cause.INCONSISTENT, "receipts/r-000000000002: " + reason, Optional.of("receipts"));
  }

  // Changes the bytes of the rollback receipt.
  private void edit(String from, String to) throws IOException {
    editReceipt(site, "r-000000000002", from, to);
  }
}
