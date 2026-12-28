package org.assemblyengine.engine.receipt;

import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.PLAN;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.SERVER;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.done;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.editReceipt;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.refusal;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that an apply receipt keeps the order in which a rollback sends its units, that a rollback
/// follows it with the units it leaves dropped, and which receipt stores the reader refuses for the
/// order.
class ReceiptRollbackOrderTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final String ORDER = "\"rollback_order\":[0,2,1]";
  private static final String UNITS_REASON =
      "units are not the units of the request of r-000000000001 in the order a rollback sends";

  @TempDir Path site;

  // Three units of one cell each, at x 0, 1 and 2.
  private static TransactionRequest threeUnits(String id) {
    var units =
        List.of(
            List.of(new Cell(new Position(0, 0, 0), AIR, STONE)),
            List.of(new Cell(new Position(1, 0, 0), AIR, STONE)),
            List.of(new Cell(new Position(2, 0, 0), AIR, STONE)));

    return new TransactionRequest(PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), units);
  }

  // A done apply receipt whose rollback sends the unit at x 0, then the one at x 2, then x 1.
  private StoredReceipt applied(ReceiptStore store) throws IOException {
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, SERVER, List.of(), List.of(), List.of(), Optional.of(List.of(0, 2, 1)));
    StoredReceipt prepared = store.prepare(inputs, ReceiptRollbackOrderTest::threeUnits);

    return store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
  }

  private String receiptOf(String id) throws IOException {
    return Files.readString(site.resolve("receipts").resolve(id).resolve("receipt.json"));
  }

  // The x of the first cell of each unit a rollback request sends, in the order it sends them.
  private static List<Long> sent(TransactionRequest rollback) {
    return rollback.units().stream().map(unit -> unit.getFirst().at().x()).toList();
  }

  @Test
  void validatesWaterOrdinalsAgainstTheActualAirWrites() throws IOException {
    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, SERVER, List.of(), List.of(), List.of(), Optional.empty(), at -> true);
    var receipt =
        store.prepare(
            inputs,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(
                        List.of(
                            new Cell(new Position(0, 0, 0), STONE, AIR),
                            new Cell(new Position(1, 0, 0), AIR, STONE)),
                        List.of(new Cell(new Position(2, 0, 0), STONE, AIR)))));
    String field = "\"running_water\":[0,2]";
    assertTrue(receiptOf(receipt.id()).contains(field));
    for (String invalid : List.of("[]", "[0,0]", "[2,0]", "[1]", "[3]", "[-1]", "[true]")) {
      String changed = "\"running_water\":" + invalid;
      editReceipt(site, receipt.id(), field, changed);
      assertInstanceOf(Reading.Refused.class, store.read(), invalid);
      editReceipt(site, receipt.id(), changed, field);
    }
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void refusesWaterOrdinalsWithoutARequest() throws IOException {
    var store = new ReceiptStore(site);
    var receipt =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                PLAN, SERVER, "minecraft:overworld", List.of(), List.of()),
            new ReceiptStore.Review(Optional.empty()));
    editReceipt(site, receipt.id(), "\"server\"", "\"running_water\":[0],\"server\"");
    assertEquals(Cause.INVALID_MEMBERS, refusal(store).cause());
  }

  @Test
  void anApplyReceiptKeepsTheOrderItWasGivenThroughCompletionAndTheReaderAcceptsIt()
      throws IOException {
    var store = new ReceiptStore(site);

    StoredReceipt applied = applied(store);

    assertTrue(receiptOf(applied.id()).contains(ORDER), receiptOf(applied.id()));
    assertEquals(Optional.of(List.of(0, 2, 1)), store.rollbackOrder(applied));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void anApplyReceiptWithoutAnOrderGetsPlainReverseOrder() throws IOException {
    var store = new ReceiptStore(site);

    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptRollbackOrderTest::threeUnits);

    assertEquals(Optional.of(List.of(2, 1, 0)), store.rollbackOrder(prepared));
  }

  @Test
  void refusesToWriteAnOrderThatIsNotEveryPositionOfTheRequestOnce() {
    var store = new ReceiptStore(site);

    for (List<Integer> order : List.of(List.of(0, 1), List.of(0, 1, 1), List.of(0, 1, 3))) {
      var inputs =
          new ReceiptStore.ApplyInputs(
              PLAN, SERVER, List.of(), List.of(), List.of(), Optional.of(order));

      assertThrows(
          EngineFault.class,
          () -> store.prepare(inputs, ReceiptRollbackOrderTest::threeUnits),
          order.toString());
    }
  }

  @Test
  void aRollbackSendsTheUnitsInTheRecordedOrder() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertEquals(List.of(0L, 2L, 1L), sent(store.request(rollback)));
    assertEquals(
        List.of(new Cell(new Position(0, 0, 0), STONE, AIR)),
        store.request(rollback).units().getFirst());
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void aRollbackThatLeavesAUnitSendsTheOthersInTheRecordedOrder() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);
    var extras =
        new ReceiptStore.RollbackExtras(
            List.of(new LeftCell(1, 0, 0, LeftCause.CHANGED)),
            new ReceiptStore.Review(Optional.empty()));

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of(), extras);

    // Plain reverse order without the unit at x 1 would send x 2 first.
    assertEquals(List.of(0L, 2L), sent(store.request(rollback)));
    assertInstanceOf(Reading.Accepted.class, store.read());
    assertTrue(receiptOf(applied.id()).contains(ORDER));
  }

  @Test
  void aRollbackOfAReceiptWithoutAnOrderSendsPlainReverseOrder() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);
    editReceipt(site, applied.id(), ORDER + ",", "");

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertEquals(Optional.empty(), store.rollbackOrder(applied));
    assertEquals(List.of(2L, 1L, 0L), sent(store.request(rollback)));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void aReaderHoldsARollbackToTheOrderOfTheReceiptItNames() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());
    editReceipt(site, applied.id(), ORDER, "\"rollback_order\":[2,1,0]");

    var refusal = refusal(store);

    assertEquals(Cause.INCONSISTENT, refusal.cause());
    assertEquals("receipts/r-000000000002: " + UNITS_REASON, refusal.reason());
  }

  @Test
  void aReaderHoldsARollbackToReverseOrderWhenTheReceiptItNamesHasNoOrder() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());
    editReceipt(site, applied.id(), ORDER + ",", "");

    var refusal = refusal(store);

    assertEquals(Cause.INCONSISTENT, refusal.cause());
    assertEquals("receipts/r-000000000002: " + UNITS_REASON, refusal.reason());
  }

  @Test
  void aReaderRefusesAnOrderThatIsNotEveryPositionOfTheRequestOnce() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    for (String order : List.of("[]", "[0,2]", "[0,2,3]", "[0,1,2,3]")) {
      editReceipt(site, applied.id(), ORDER, "\"rollback_order\":" + order);

      var refusal = refusal(store);

      assertEquals(Cause.INCONSISTENT, refusal.cause(), order);
      assertEquals(
          "receipts/r-000000000001: rollback_order is not a permutation of the positions of the"
              + " units of request.json",
          refusal.reason(),
          order);
      editReceipt(site, applied.id(), "\"rollback_order\":" + order, ORDER);
    }
  }

  @Test
  void aReaderRefusesAnOrderThatHoldsAPositionTwiceOrNegativeOrNotAnInteger() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);

    for (String order : List.of("[0,2,2]", "[0,2,-1]", "[0,2,\"1\"]", "{}")) {
      editReceipt(site, applied.id(), ORDER, "\"rollback_order\":" + order);

      assertEquals(Cause.INVALID_MEMBERS, refusal(store).cause(), order);
      editReceipt(site, applied.id(), "\"rollback_order\":" + order, ORDER);
    }
  }

  @Test
  void aReaderRefusesAnOrderOnARollbackReceiptAndOnAnIndexOnlyReceipt() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = applied(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());
    editReceipt(site, "r-000000000002", "\"rolls_back\"", "\"rollback_order\":[0],\"rolls_back\"");

    assertEquals(Cause.INVALID_MEMBERS, refusal(store).cause());

    editReceipt(site, "r-000000000002", "\"rollback_order\":[0],", "");
    store.prepareIndexOnly(
        new ReceiptStore.IndexOnlyInputs(PLAN, SERVER, "minecraft:overworld", List.of(), List.of()),
        new ReceiptStore.Review(Optional.empty()));
    editReceipt(site, "r-000000000003", "\"server\"", "\"rollback_order\":[0],\"server\"");

    var refusal = refusal(store);

    assertEquals(Cause.INVALID_MEMBERS, refusal.cause());
    assertTrue(
        refusal.reason().contains("rollback_order only when it has a request"), refusal.reason());
  }

  @Test
  void aRewriteOfAReceiptWithBothAnOrderAndSupportsKeepsBothUnchanged() throws IOException {
    var store = new ReceiptStore(site);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN,
            SERVER,
            List.of(),
            List.of(),
            List.of(new Position(5, 0, 0)),
            Optional.of(List.of(1, 2, 0)));
    StoredReceipt prepared = store.prepare(inputs, ReceiptRollbackOrderTest::threeUnits);
    String before = receiptOf(prepared.id());

    store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    String after = receiptOf(prepared.id());
    assertTrue(before.contains("\"rollback_order\":[1,2,0]"), before);
    assertTrue(after.contains("\"rollback_order\":[1,2,0]"), after);
    assertTrue(after.contains("\"supports\":[[5,0,0]]"), after);
  }
}
