package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReceipts.SERVER;
import static org.assemblyengine.engine.apply.RollbackReceipts.done;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.RollbackReplies.keyOf;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.reconciling;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.assemblyengine.engine.apply.RollbackReplies.state;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.assemblyengine.engine.apply.RollbackSite.Sandbox;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins receipt reconciliation and index locking before rollback decisions.
class RollbackReconciliationTest {
  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  @Test
  void holdsTheIndexLockFromBeforeItReadsTheStoreUntilItEnds() throws IOException {
    receiptFiles.appliedReceipt();
    String key = keyOf("r-000000000002");
    var held = new CopyOnWriteArrayList<Boolean>();

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on("POST /v1/transactions", reply(202, state(key, new Progress.Done(1728005), 3)))
          .observing(request -> {
            // A second take in this process fails while the first is held.
            try (IndexFiles.Lock _ = IndexFiles.lock(site)) {
              held.add(false);
            } catch (OverlappingFileLockException e) {
              held.add(true);
            } catch (EngineIoException e) {
              throw new AssertionError(e);
            }
          });

      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
    }

    // Both requests, the info and the submission, were sent while the rollback held the lock.
    assertEquals(List.of(true, true), held);
    // It is released once the rollback ends.
    try (IndexFiles.Lock _ = IndexFiles.lock(site)) {
      assertTrue(Files.exists(site.resolve(".ae/index/lock")));
    } catch (EngineIoException e) {
      throw new AssertionError(e);
    }
  }

  @Test
  void completesARollbackThatWasDoneButNotApplyingBeforeDecliningTheReceipt() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    store.complete(rollback, done(rollback, 1728005));

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);

      // Finishing the interrupted move is reconciliation's, done before the decision
      // and with no request, so the receipt is then `rolled_back`.
      assertEquals(
          new RollbackOutcome.Declined(applied.id(), Reason.ALREADY_ROLLED_BACK),
          siteFiles.rollBack(applied.id()));

      assertEquals(List.of(), sandbox.requests());
    }

    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(receiptFiles.receipt(rollback.id()).contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(0, IndexSites.view(site).recordCount());
    receiptFiles.assertStoreReads();
  }

  @Test
  void leavesTheNamedReceiptDoneWhenReconciliationCannotReadThePartialIndex() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    store.complete(rollback, done(rollback, 1728005));

    Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertEquals(
          List.of("AE5003 fingerprint_mismatch"), refusal(siteFiles.rollBack(applied.id())));

      assertEquals(List.of(), sandbox.requests());
    }

    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"done\"}"));
    assertFalse(receiptFiles.receipt(rollback.id()).contains("\"index\""));
    assertEquals(List.of(applied.id(), rollback.id()), receiptFiles.receipts());
  }

  @Test
  void settlesAPreparedRollbackByItsLookupBeforeDecliningTheReceipt() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    var recorded = new TransactionState.Request.Recorded(rollback.requestFingerprint());
    var state =
        new TransactionState(
            rollback.sentRequest().key(), recorded, 3, 3, new Progress.Done(1728005));

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(lookupRoute(rollback.sentRequest().key()), reply(200, state));

      // The prepared rollback ended `done` on the mod, so the receipt it names is rolled back and
      // unmerged, and a second rollback is declined.
      assertEquals(
          new RollbackOutcome.Declined(applied.id(), Reason.ALREADY_ROLLED_BACK),
          siteFiles.rollBack(applied.id()));

      assertEquals(reconciling(rollback.id()), sandbox.requests());
    }

    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"rolled_back\"}"));
    assertTrue(receiptFiles.receipt(rollback.id()).contains("\"state\":\"done\""));
    assertTrue(receiptFiles.receipt(rollback.id()).contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(0, IndexSites.view(site).recordCount());
    receiptFiles.assertStoreReads();
  }

  @Test
  void declinesTheReceiptADoneRollbackWithIndexNamesAndLeavesTheStoreAsItWasBeforeAnyRequest()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    IndexView merged = IndexSites.view(site);
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    StoredReceipt completed = store.complete(rollback, done(rollback, 1728005));
    // The unmerge reached the index before the applied receipt was set `rolled_back`, an order the
    // engine never writes but a site copied file by file during a rollback can hold.
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var current = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
      IndexFiles.commit(
          lock,
          site,
          store,
          current,
          IndexChange.unmerge(
              merged, applied, completed, Rollbacker.cells(store, applied).chunks()));
    }

    assertTrue(receiptFiles.receipt(rollback.id()).contains("\"index\":{\"after\":\"sha256:"));
    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"done\"}"));
    receiptFiles.assertStoreReads();

    String before = receiptFiles.receipt(applied.id()) + receiptFiles.receipt(rollback.id());

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // The rollback that is done undid the cells, so a second one would undo them twice.
      assertEquals(
          new RollbackOutcome.Declined(applied.id(), Reason.ALREADY_ROLLED_BACK),
          siteFiles.rollBack(applied.id()));

      assertEquals(List.of(), sandbox.requests());
    }

    assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
    assertEquals(before, receiptFiles.receipt(applied.id()) + receiptFiles.receipt(rollback.id()));
    receiptFiles.assertStoreReads();
  }

  @Test
  void reconcilesWithTheServersFileTheCommandLineNamesAndNoOtherPath() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    var recorded = new TransactionState.Request.Recorded(rollback.requestFingerprint());
    var state =
        new TransactionState(
            rollback.sentRequest().key(), recorded, 3, 3, new Progress.Done(1728005));

    try (var sandbox = new ScriptedMod()) {
      // The site has no `servers.json`: only the file the command line names tells reconciliation
      // where the prepared rollback's server is.
      siteFiles.servers("config/lookup.json", sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(lookupRoute(rollback.sentRequest().key()), reply(200, state));

      RollbackOutcome outcome =
          new Rollbacker(site).rollBack(applied.id(), "config/lookup.json", "sandbox");

      assertEquals(new RollbackOutcome.Declined(applied.id(), Reason.ALREADY_ROLLED_BACK), outcome);
      assertEquals(reconciling(rollback.id()), sandbox.requests());
    }

    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"rolled_back\"}"));
    receiptFiles.assertStoreReads();
  }

  @Test
  void refusesWhileAPreparedRollbackMayStillBeRunningAndChangesNothing() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = receiptFiles.appliedReceipt();
    StoredReceipt rollback = store.prepareRollback(applied, SERVER, 1728600, Map.of());
    var recorded = new TransactionState.Request.Recorded(rollback.requestFingerprint());
    var state =
        new TransactionState(rollback.sentRequest().key(), recorded, 3, 1, new Progress.Running());

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(lookupRoute(rollback.sentRequest().key()), reply(200, state));

      // Another request would leave two live rollbacks of one receipt, so the rollback ends with
      // `AE6014` `not_ended`, named by the prepared rollback receipt, and sends nothing more.
      RollbackOutcome outcome = siteFiles.rollBack(applied.id());

      assertEquals(List.of("AE6014 not_ended"), refusal(outcome));
      assertEquals(
          List.of(rollback.id()),
          assertInstanceOf(RollbackOutcome.Refused.class, outcome).findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .toList());
      assertEquals(reconciling(rollback.id()), sandbox.requests());
    }

    assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
    assertTrue(receiptFiles.receipt(rollback.id()).endsWith("\"state\":\"prepared\"}"));
    assertTrue(receiptFiles.receipt(applied.id()).endsWith("\"state\":\"done\"}"));
  }

  @Test
  void settlesAPreparedApplyBySearchingItsTransactionAndDeclinesItWhenTheModFailedIt()
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared = store.prepare(PLAN, SERVER, List.of(), RollbackReceipts::applied);
    var failure =
        new Failure(
            FailureCode.EXPECTATION_FAILED,
            "A cell does not hold the content the transaction expects.",
            List.of(new Place.AtCell(new Position(1, 0, 0))),
            0);
    var recorded = new TransactionState.Request.Recorded(prepared.requestFingerprint());
    var state =
        new TransactionState(
            prepared.sentRequest().key(),
            recorded,
            3,
            0,
            new Progress.Failed(failure, 1728001, List.of()));

    try (var sandbox = new ScriptedMod()) {
      siteFiles.servers(sandbox, Sandbox.YES);
      sandbox
          .on("GET /v1/info", info(1728000))
          .on(lookupRoute(prepared.sentRequest().key()), reply(200, state));

      // The rollback looks the transaction up once and never sends the request again
      // and the receipt it settled is `failed`, so there is nothing to undo.
      assertEquals(
          new RollbackOutcome.Declined(prepared.id(), Reason.NOT_DONE),
          siteFiles.rollBack(prepared.id()));

      assertEquals(reconciling(prepared.id()), sandbox.requests());
    }

    assertTrue(receiptFiles.receipt(prepared.id()).contains("\"state\":\"failed\""));
    assertTrue(receiptFiles.receipt(prepared.id()).contains("\"code\":\"expectation_failed\""));
    receiptFiles.assertStoreReads();
  }
}
