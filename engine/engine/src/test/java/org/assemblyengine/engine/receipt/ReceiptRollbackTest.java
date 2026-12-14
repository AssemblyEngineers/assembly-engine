package org.assemblyengine.engine.receipt;

import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.PLAN;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.SERVER;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.done;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.editReceipt;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.listing;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.refusal;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.request;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.transactionId;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rollback receipt construction, completion, and validation across receipts.
class ReceiptRollbackTest {
  private static final String ROLLED_BACK = "r-000000000001, the receipt it rolls back";
  private static final String UNITS =
      "units are not the units of the request of r-000000000001 in the order a rollback sends";

  @TempDir Path site;

  // The refusal of an inconsistency found at the receipt, which the reason names and the finding
  // places at the store.
  private static Refusal found(String receipt, String reason) {
    return new Refusal(
        Cause.INCONSISTENT, "receipts/" + receipt + ": " + reason, Optional.of("receipts"));
  }

  // Two units, the cells at x 0 and 1 and then the cell at x 2, each expecting air.
  private static TransactionRequest twoUnits(String id) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    var first =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(1, 0, 0), air, dirt));
    var second = List.of(new Cell(new Position(2, 0, 0), air, stone));
    return new TransactionRequest(
        PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(first, second));
  }

  private StoredReceipt appliedTwoUnits(ReceiptStore store) throws IOException {
    StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), ReceiptRollbackTest::twoUnits);
    return store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
  }

  @Test
  void buildsARollbackRequestFromTheReceiptAloneWithUnitsAndCellsReversedAndContentSwapped()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var dirt = new Content.Plain("minecraft:dirt", Map.of());

    assertEquals("r-000000000002", rollback.id());
    assertEquals(new StoredReceipt.Kind.Rollback("r-000000000001", List.of()), rollback.kind());
    assertEquals(new StoredReceipt.Status.Prepared(), rollback.status());
    assertEquals(PLAN, rollback.planId());
    // The key is the plan id, a colon and the new receipt's id, the tick is the one given, and
    // dimension and masks are the apply's.
    var reversedSecond = List.of(new Cell(new Position(2, 0, 0), stone, air));
    var reversedFirst =
        List.of(
            new Cell(new Position(1, 0, 0), dirt, air),
            new Cell(new Position(0, 0, 0), stone, air));
    assertEquals(
        new TransactionRequest(
            PLAN + ":r-000000000002",
            "minecraft:overworld",
            1729000,
            Map.of(),
            List.of(reversedSecond, reversedFirst)),
        store.request(rollback));
    assertArrayEquals(
        store.request(rollback).toBytes(),
        Files.readAllBytes(site.resolve("receipts/r-000000000002/request.json")));
    assertEquals(
        "{\"kind\":\"rollback\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000002\",\"request\":\""
            + rollback.requestFingerprint()
            + "\",\"rolls_back\":\"r-000000000001\",\"server\":\"sandbox\",\"state\":\"prepared\"}",
        Files.readString(
            site.resolve("receipts/r-000000000002/receipt.json"), StandardCharsets.UTF_8));
    // The reader checks the request against the receipt it names.
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void keepsTheDimensionOfTheApplyInTheRollback() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(
            PLAN,
            SERVER,
            List.of(),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id,
                    "minecraft:the_nether",
                    1728600,
                    Map.of(),
                    request(id).units()));
    StoredReceipt applied = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertEquals("minecraft:the_nether", store.request(rollback).dimension());
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void keepsTheMasksOfTheApplyInTheRollback() throws IOException {
    var store = new ReceiptStore(site);
    var mask = new Mask(List.of(), List.of(), List.of());
    StoredReceipt prepared =
        store.prepare(
            PLAN,
            SERVER,
            List.of(),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of("minecraft:stone", mask),
                    request(id).units()));
    StoredReceipt applied = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertEquals(Map.of("minecraft:stone", mask), store.request(rollback).masks());
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void addsEachPostPropertyAfterTheApplyMaskProperties() throws IOException {
    var store = new ReceiptStore(site);
    var mask = new Mask(List.of("east", "north"), List.of(), List.of());
    StoredReceipt prepared =
        store.prepare(
            PLAN,
            SERVER,
            List.of(),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of("minecraft:cobblestone_wall", mask),
                    request(id).units()));
    StoredReceipt applied = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    StoredReceipt rollback =
        store.prepareRollback(applied, SERVER, 1729000, Map.of("minecraft:cobblestone_wall", "up"));

    assertEquals(
        Map.of(
            "minecraft:cobblestone_wall",
            new Mask(List.of("east", "north", "up"), List.of(), List.of())),
        store.request(rollback).masks());
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void movesTheAppliedReceiptToRolledBackWhenItsRollbackIsDoneAndChangesNothingElse()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    byte[] request = Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json"));
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());
    StoredReceipt doneRollback =
        store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));

    StoredReceipt undone = store.markRolledBack(applied, doneRollback);

    assertEquals("rolled_back", undone.status().text());
    assertArrayEquals(
        request, Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json")));
    assertEquals(
        "{\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + applied.requestFingerprint()
            + "\",\"result\":{\"cells\":3,\"finished_tick\":1728003,\"id\":\""
            + transactionId(applied.sentRequest().key())
            + "\",\"key\":\""
            + applied.sentRequest().key()
            + "\",\"state\":\"done\",\"written\":3},\"rollback_order\":[1,0],"
            + "\"server\":\"sandbox\",\"state\":\"rolled_back\"}",
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void aStoreWhoseRollbackIsDoneBeforeTheAppliedReceiptMovedStillReads() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));

    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void refusesToMarkRolledBackWithoutADoneRollbackThatNamesTheReceiptOrFromAnyOtherState()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    // The rollback has not ended.
    assertThrows(EngineFault.class, () -> store.markRolledBack(applied, rollback));

    StoredReceipt doneRollback =
        store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));
    StoredReceipt undone = store.markRolledBack(applied, doneRollback);

    // The receipt is already rolled back, and an apply receipt is not a rollback of anything.
    assertThrows(EngineFault.class, () -> store.markRolledBack(undone, doneRollback));
    assertThrows(EngineFault.class, () -> store.markRolledBack(applied, applied));

    // A done apply receipt and a done rollback, but the rollback names another receipt.
    StoredReceipt other = appliedTwoUnits(store);
    assertThrows(EngineFault.class, () -> store.markRolledBack(other, doneRollback));
  }

  @Test
  void refusesToPrepareARollbackOfAReceiptThatIsNotADoneApply() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), ReceiptRollbackTest::twoUnits);

    assertThrows(
        EngineFault.class, () -> store.prepareRollback(prepared, SERVER, 1729000, Map.of()));

    StoredReceipt applied = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertThrows(
        EngineFault.class, () -> store.prepareRollback(rollback, SERVER, 1729000, Map.of()));

    // A rollback that is done is still not an apply receipt.
    StoredReceipt doneRollback =
        store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));

    assertThrows(
        EngineFault.class, () -> store.prepareRollback(doneRollback, SERVER, 1729000, Map.of()));
    assertEquals(List.of("r-000000000001", "r-000000000002"), listing(site.resolve("receipts")));
  }

  @Test
  void refusesARollbackThatNamesNoReceiptOfTheStore() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(appliedTwoUnits(store), SERVER, 1729000, Map.of());

    editReceipt(
        site,
        "r-000000000002",
        "\"rolls_back\":\"r-000000000001\"",
        "\"rolls_back\":\"r-000000000009\"");

    assertEquals(
        found(
            "r-000000000002",
            "rolls_back names r-000000000009, which is not a receipt of the store"),
        refusal(store));
  }

  @Test
  void refusesARollbackThatNamesItself() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(appliedTwoUnits(store), SERVER, 1729000, Map.of());

    editReceipt(
        site,
        "r-000000000002",
        "\"rolls_back\":\"r-000000000001\"",
        "\"rolls_back\":\"r-000000000002\"");

    assertEquals(
        found("r-000000000002", "rolls_back names r-000000000002, which does not have a lower id"),
        refusal(store));
  }

  @Test
  void refusesARollbackThatNamesAReceiptWithAHigherId() throws IOException {
    var store = new ReceiptStore(site);
    store.prepareRollback(appliedTwoUnits(store), SERVER, 1729000, Map.of());
    appliedTwoUnits(store);

    editReceipt(
        site,
        "r-000000000002",
        "\"rolls_back\":\"r-000000000001\"",
        "\"rolls_back\":\"r-000000000003\"");

    assertEquals(
        found("r-000000000002", "rolls_back names r-000000000003, which does not have a lower id"),
        refusal(store));
  }

  @Test
  void refusesARollbackOfARollback() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());
    store.prepareRollback(applied, SERVER, 1729000, Map.of());

    editReceipt(
        site,
        "r-000000000003",
        "\"rolls_back\":\"r-000000000001\"",
        "\"rolls_back\":\"r-000000000002\"");

    assertEquals(
        found("r-000000000003", "rolls_back names r-000000000002, which is not an apply receipt"),
        refusal(store));
  }

  @Test
  void refusesASecondRollbackOfOneApplyThatHasNotFailedAndNamesTheFirst() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());
    store.prepareRollback(applied, SERVER, 1729000, Map.of());

    assertEquals(
        found(
            "r-000000000003",
            "rolls_back names r-000000000001, which r-000000000002, a rollback receipt that has"
                + " not failed, already names"),
        refusal(store));
  }

  @Test
  void refusesARollbackOfAReceiptThatIsNeitherDoneNorRolledBack() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    store.prepareRollback(applied, SERVER, 1729000, Map.of());

    Files.writeString(
        site.resolve("receipts/r-000000000001/receipt.json"),
        "{\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + applied.requestFingerprint()
            + "\",\"server\":\"sandbox\",\"state\":\"prepared\"}",
        StandardCharsets.UTF_8);

    assertEquals(
        found(
            "r-000000000002", "rolls_back names r-000000000001, which is not done or rolled_back"),
        refusal(store));
  }

  @Test
  void refusesARollbackWhosePlanIdIsNotThatOfTheReceiptItNames() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt rollback =
        store.prepareRollback(appliedTwoUnits(store), SERVER, 1729000, Map.of());
    String other = "p-0123456789abcdef";
    TransactionRequest sent = store.request(rollback);
    // The key follows the plan id, so that only the rule that a rollback has the plan id of the
    // receipt it names is broken.
    rewriteRequest(
        rollback.id(),
        new TransactionRequest(
            other + ":" + rollback.id(),
            sent.dimension(),
            sent.notAfterTick(),
            sent.masks(),
            sent.units()));
    editReceipt(
        site, rollback.id(), "\"plan_id\":\"" + PLAN + "\"", "\"plan_id\":\"" + other + "\"");

    assertEquals(
        found("r-000000000002", "plan_id is not the plan id of " + ROLLED_BACK), refusal(store));
  }

  @Test
  void refusesARollbackRequestWithAnotherDimension() throws IOException {
    Refusal refused =
        refusalAfterRewritingTheRollback(sent ->
            new TransactionRequest(
                sent.key(),
                "minecraft:the_nether",
                sent.notAfterTick(),
                sent.masks(),
                sent.units()));

    assertEquals(
        found("r-000000000002", "dimension is not the dimension of " + ROLLED_BACK), refused);
  }

  @Test
  void refusesARollbackRequestWithOtherMasks() throws IOException {
    var mask = new Mask(List.of(), List.of(), List.of());
    Refusal refused =
        refusalAfterRewritingTheRollback(sent ->
            new TransactionRequest(
                sent.key(),
                sent.dimension(),
                sent.notAfterTick(),
                Map.of("minecraft:stone", mask),
                sent.units()));

    assertEquals(
        found("r-000000000002", "masks are not the masks of the request of r-000000000001"),
        refused);
  }

  @Test
  void refusesARollbackRequestWhoseUnitsAreNotInReverseOrder() throws IOException {
    Refusal refused =
        refusalAfterRewritingTheRollback(
            sent -> withUnits(sent, List.of(sent.units().get(1), sent.units().get(0))));

    assertEquals(found("r-000000000002", UNITS), refused);
  }

  @Test
  void refusesARollbackRequestWhoseCellsAreNotInReverseOrderInTheirUnit() throws IOException {
    Refusal refused =
        refusalAfterRewritingTheRollback(
            sent -> withUnits(sent, List.of(sent.units().get(0), sent.units().get(1).reversed())));

    assertEquals(found("r-000000000002", UNITS), refused);
  }

  @Test
  void refusesARollbackRequestWithOneWrongExpect() throws IOException {
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    Refusal refused =
        refusalAfterRewritingTheRollback(sent -> {
          Cell first = sent.units().get(0).get(0);
          return withFirstCell(sent, new Cell(first.at(), dirt, first.write()));
        });

    assertEquals(
        found(
            "r-000000000002",
            "a cell's expect is not the write of its cell in the request of r-000000000001"),
        refused);
  }

  @Test
  void refusesARollbackRequestWithOneWrongWrite() throws IOException {
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    Refusal refused =
        refusalAfterRewritingTheRollback(sent -> {
          Cell first = sent.units().get(0).get(0);
          return withFirstCell(sent, new Cell(first.at(), first.expect(), dirt));
        });

    assertEquals(
        found(
            "r-000000000002",
            "a cell's write is not the expect of its cell in the request of r-000000000001"),
        refused);
  }

  @Test
  void failsWhenARequestFileChangesToAnotherValidRequestAfterTheReceiptWasRead()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1729000, Map.of());
    var read = new ArrayList<StoredReceipt>();
    for (StoredReceipt receipt : List.of(applied, rollback)) {
      Path directory = site.resolve("receipts").resolve(receipt.id());
      read.add(
          ReceiptFiles.read(
              receipt.id(),
              Files.readAllBytes(directory.resolve("receipt.json")),
              new ReceiptFiles.RequestBytes(
                  Optional.of(Files.readAllBytes(directory.resolve("request.json")))),
              new ReceiptReading.Context("")));
    }

    assertEquals(
        Optional.empty(), CrossReceiptRules.check(read, store::request, store::rollbackOrder));

    // The file becomes another request that is a correct reversal, which the reader never
    // fingerprinted.
    TransactionRequest sent = store.request(rollback);
    Files.write(
        site.resolve("receipts/r-000000000002/request.json"),
        new TransactionRequest(
                sent.key(), sent.dimension(), sent.notAfterTick() + 1, sent.masks(), sent.units())
            .toBytes());

    assertThrows(
        EngineFault.class,
        () -> CrossReceiptRules.check(read, store::request, store::rollbackOrder));
  }

  @Test
  void refusesToBuildARollbackFromARequestFileThatChangedSinceItWasRead() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = appliedTwoUnits(store);
    TransactionRequest sent = store.request(applied);
    Files.write(
        site.resolve("receipts/r-000000000001/request.json"),
        new TransactionRequest(
                sent.key(), sent.dimension(), sent.notAfterTick() + 1, sent.masks(), sent.units())
            .toBytes());

    assertThrows(EngineFault.class, () -> store.request(applied));
    assertThrows(
        EngineFault.class, () -> store.prepareRollback(applied, SERVER, 1729000, Map.of()));
    assertEquals(List.of("r-000000000001"), listing(site.resolve("receipts")));
  }

  // An apply of two units and its rollback, whose request is replaced by what `rewrite` makes of it
  // and whose receipt names the new bytes, so that only the rules between the two are broken.
  private Refusal refusalAfterRewritingTheRollback(UnaryOperator<TransactionRequest> rewrite)
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt rollback =
        store.prepareRollback(appliedTwoUnits(store), SERVER, 1729000, Map.of());

    rewriteRequest(rollback.id(), rewrite.apply(store.request(rollback)));

    return refusal(store);
  }

  private static TransactionRequest withUnits(TransactionRequest request, List<List<Cell>> units) {
    return new TransactionRequest(
        request.key(), request.dimension(), request.notAfterTick(), request.masks(), units);
  }

  // The request with its first cell replaced and every other cell as it was.
  private static TransactionRequest withFirstCell(TransactionRequest request, Cell first) {
    var units = new ArrayList<List<Cell>>();
    for (List<Cell> unit : request.units()) {
      units.add(new ArrayList<>(unit));
    }
    units.get(0).set(0, first);
    return withUnits(request, units);
  }

  // Writes the request as the receipt's `request.json` and names its fingerprint in `receipt.json`.
  private void rewriteRequest(String id, TransactionRequest request) throws IOException {
    Path directory = site.resolve("receipts").resolve(id);
    String before = ReceiptFiles.fingerprint(Files.readAllBytes(directory.resolve("request.json")));

    byte[] bytes = request.toBytes();
    Files.write(directory.resolve("request.json"), bytes);
    editReceipt(site, id, before, ReceiptFiles.fingerprint(bytes));
  }
}
