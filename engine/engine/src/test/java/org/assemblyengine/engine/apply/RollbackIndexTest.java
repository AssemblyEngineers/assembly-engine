package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.RollbackReceipts.PLAN;
import static org.assemblyengine.engine.apply.RollbackReceipts.SERVER;
import static org.assemblyengine.engine.apply.RollbackReceipts.done;
import static org.assemblyengine.engine.apply.RollbackReplies.lookupRoute;
import static org.assemblyengine.engine.apply.RollbackReplies.reconciling;
import static org.assemblyengine.engine.apply.RollbackReplies.refusal;
import static org.assemblyengine.engine.apply.RollbackReplies.reply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.RollbackOutcome.Reason;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rollback index unmerge and decisions about later claims, changes and dependencies.
class RollbackIndexTest {
  // A cell east of the cells of `applied`, in the next chunk, which a plan adopts.
  private static final Position FAR = new Position(16, 0, 0);
  private static final StoredReceipt.ConfirmChunk FAR_CHUNK = new StoredReceipt.ConfirmChunk(1, 0);
  // The chunk of the cells of `applied`.
  private static final StoredReceipt.ConfirmChunk NEAR_CHUNK = new StoredReceipt.ConfirmChunk(0, 0);

  @TempDir Path site;
  private RollbackReceipts receiptFiles;
  private RollbackSite siteFiles;

  @BeforeEach
  void fixtures() {
    receiptFiles = new RollbackReceipts(site);
    siteFiles = new RollbackSite(site);
  }

  // The request of an apply of one cell at the position in the dimension.
  private static ReceiptStore.RequestBuilder oneCell(String dimension, Position at) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());

    return id ->
        new TransactionRequest(
            PLAN + ":" + id,
            dimension,
            1728600,
            Map.of(),
            List.of(List.of(new Cell(at, air, stone))));
  }

  @Test
  void unmergesTheReceiptSoTheIndexHoldsTheRecordsItHeldBeforeTheApply() throws IOException {
    StoredReceipt first = receiptFiles.appliedReceipt(RollbackReceipts::applied, "floor");
    IndexView before = IndexSites.view(site);
    receiptFiles.appliedReceipt(RollbackReceipts::applied, "wall");
    IndexView merged = IndexSites.view(site);

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000002"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    // The unmerge removes the records the apply added and revives those it retired.
    IndexView after = IndexSites.view(site);

    assertEquals(before.chunks(), after.chunks());
    assertEquals(3, after.recordCount());
    // The tables keep every name and the counters their values, and
    // the manifest names the rollback receipt, which has `index`.
    assertEquals(merged.manifest().elements(), after.manifest().elements());
    assertEquals(merged.manifest().roles(), after.manifest().roles());
    assertEquals(merged.manifest().nextElement(), after.manifest().nextElement());
    assertEquals(merged.manifest().nextRole(), after.manifest().nextRole());
    assertEquals("r-000000000003", after.manifest().receipt());
    assertTrue(receiptFiles.receipt("r-000000000003").contains("\"index\":{\"after\":\"sha256:"));
    assertTrue(receiptFiles.receipt(first.id()).endsWith("\"state\":\"done\"}"));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    receiptFiles.assertStoreReads();
  }

  @Test
  void removesTheChunkFilesOfAnApplyIntoAnEmptyIndex() throws IOException {
    receiptFiles.appliedReceipt();

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    // A chunk left with no record has no file, and its directories go with it.
    assertEquals(0, IndexSites.view(site).recordCount());
    assertFalse(Files.exists(site.resolve("index/minecraft")));
    assertTrue(Files.exists(site.resolve("index/manifest.json")));
  }

  @Test
  void refusesWhenADoneApplyTheIndexNeverMergedHasNoPlanToMergeBeforeAnyRequest()
      throws IOException {
    receiptFiles.doneReceipt(RollbackReceipts::applied);

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      // Reconciliation merges a done apply with the plan its `plan_id` names,
      // and the site holds none, so the rollback ends there.
      assertEquals(List.of("AE5006 unknown"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
    assertTrue(receiptFiles.receipt("r-000000000001").endsWith("\"state\":\"done\"}"));
    assertFalse(Files.exists(site.resolve("index")));
  }

  @Test
  void refusesAnUnmergedDoneApplyWithADamagedPlanAsTheReaderSaysBeforeAnyRequest()
      throws IOException {
    receiptFiles.doneReceipt(RollbackReceipts::applied);
    DamagedPlans.put(site, PLAN);

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      assertEquals(
          List.of("AE5006 invalid_members"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
    }
    assertFalse(Files.exists(site.resolve("index")));
  }

  @Test
  void declinesAnApplyWhoseCellALaterMergedApplyWritesBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)), "wall");

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // The later apply wrote the cell, so the rollback would overwrite it.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  // Writes an apply receipt of the request, done and merged, with each cell a scoped claim of the
  // element under `core:glaze`.
  private StoredReceipt claimingReceipt(ReceiptStore.RequestBuilder request, String element)
      throws IOException {
    StoredReceipt done = receiptFiles.doneReceipt(request);
    var store = new ReceiptStore(site);

    return IndexSites.merge(
        site, done, IndexSites.claiming(PLAN, store.request(done), element, "core:glaze"));
  }

  @Test
  void declinesAsClaimedAnApplyWhoseCellALaterScopedClaimHoldsBeforeAnyRequest()
      throws IOException {
    receiptFiles.appliedReceipt();
    claimingReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)), "paint");

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // The claim is active at a cell of the request, so the cause is `claimed` and not the
      // `touched` that holds for the same cell.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.CLAIMED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
  }

  @Test
  void declinesAsTouchedAnApplyWhoseCellsALaterScopedClaimNoLongerHolds() throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    claimingReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)), "paint");
    // A third apply writes the cell again, which retires the claim's record.
    StoredReceipt third =
        receiptFiles.doneReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)));
    IndexSites.merge(site, third, IndexSites.unowned(PLAN, store.request(third)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      // The record of the scoped role is a tombstone, so no claim is active.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void rollsBackTheApplyOfAScopedClaimThatNoLaterReceiptHolds() throws IOException {
    receiptFiles.appliedReceipt();
    claimingReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)), "paint");

    try (var sandbox = siteFiles.doneSandbox("r-000000000003", 1)) {
      // The claim's own receipt is rolled back first, as the finding says (the claim holds
      // only for a later receipt's claim).
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000002"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
    // The claim's record is gone and the earlier apply's records are as they were.
    assertEquals(
        List.of(1L),
        IndexSites.view(site).chunks().values().stream()
            .flatMap(List::stream)
            .map(IndexRecord::since)
            .distinct()
            .toList());
  }

  @Test
  void declinesAsTouchedAnApplyAScopedClaimTouchedWhenTheIndexPartIsRefused() throws IOException {
    receiptFiles.appliedReceipt();
    claimingReceipt(oneCell("minecraft:overworld", new Position(2, 0, 0)), "paint");
    Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // The partial read refuses, so the row `claimed` does not hold, and `touched` is decided
      // first as before.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void rollsBackAnApplyOnceALaterPreparedApplyThatWroteItsCellIsSettledAsFailed()
      throws IOException {
    receiptFiles.appliedReceipt();
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(
            PLAN, SERVER, List.of(), oneCell("minecraft:overworld", new Position(2, 0, 0)));
    var other = new TransactionState.Request.Recorded(ScriptedMod.LAST_POSTED);
    // The mod holds the key for another body, so the later request never ran.
    var state =
        new TransactionState(prepared.sentRequest().key(), other, 1, 1, new Progress.Done(1728004));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      sandbox.on(lookupRoute(prepared.sentRequest().key()), reply(200, state));

      // Reconciliation settles the receipt before the decision, so the apply that might have
      // written the cell does not hold the rollback back.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));

      assertEquals(reconciling("r-000000000002"), sandbox.requests().subList(0, 2));
    }
    assertTrue(receiptFiles.receipt("r-000000000002").endsWith("\"state\":\"failed\"}"));
    assertFalse(receiptFiles.receipt("r-000000000002").contains("\"result\""));
    receiptFiles.assertStoreReads();
  }

  @Test
  void rollsBackAnApplyWhoseCellsALaterApplyWroteOnlyInAnotherDimension() throws IOException {
    receiptFiles.appliedReceipt();
    receiptFiles.appliedReceipt(oneCell("minecraft:the_nether", new Position(2, 0, 0)), "wall");

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // A cell of another dimension at the same position is another cell.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
  }

  @Test
  void declinesAnApplyWhoseCellALaterAppliesPlanAdoptedBeforeAnyRequest() throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    // The later apply adopts the cell [1, 0, 0] of the first apply's request and writes a cell
    // elsewhere, so no request has a cell in common. Its merge puts a record of the
    // cell beside the first apply's, with a `since` greater than the first apply's number, which
    // only the index tells.
    StoredReceipt done =
        IndexSites.done(site, PLAN, List.of(NEAR_CHUNK), oneCell("minecraft:overworld", FAR));
    IndexSites.merge(
        site,
        done,
        IndexSites.adopting(PLAN, store.request(done), "wall", List.of(new Position(1, 0, 0))));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
  }

  @Test
  void settlesAnInterruptedUnmergeBeforeItDecidesSoTheRecordsItLeftAreNoLongerThere()
      throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    StoredReceipt later =
        receiptFiles.appliedReceipt(oneCell("minecraft:overworld", new Position(1, 0, 0)), "wall");
    // The later apply's rollback is done and the receipt rolled back, and a stop came before its
    // unmerge, so the index still holds the later apply's records and the rollback receipt has no
    // `index`.
    StoredReceipt rollback = store.prepareRollback(later, SERVER, 1728600, Map.of());
    store.markRolledBack(later, store.complete(rollback, done(rollback, 1728005)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      // Rollback reconciles first: it unmerges the later apply, which
      // sends no request, and then nothing holds the first apply back.
      assertEquals(
          new RollbackOutcome.RolledBack(
              "r-000000000004", "r-000000000001", "receipts/r-000000000004", 3),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests());
    }
    assertTrue(receiptFiles.receipt("r-000000000003").contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(0, IndexSites.view(site).recordCount());
    receiptFiles.assertStoreReads();
  }

  @Test
  void completesAPendingChangeOfTheIndexBeforeItReconcilesSoTheMergeNeedsNoPlan()
      throws IOException {
    StoredReceipt done = receiptFiles.doneReceipt(RollbackReceipts::applied);
    IndexSites.leavePendingMerge(
        site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), "floor"));

    assertFalse(receiptFiles.receipt(done.id()).contains("\"index\""));

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      // The first step of a rollback completes the change, so the receipt has
      // its `index` and reconciliation has nothing to merge. Without that step it would look for
      // the plan, which the site does not keep, and refuse with `AE5006`.
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(done.id()));

      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertTrue(receiptFiles.receipt(done.id()).contains("\"index\":{\"after\":\"sha256:"));
    assertEquals(0, IndexSites.view(site).recordCount());
    receiptFiles.assertStoreReads();
  }

  @Test
  void refusesAnIndexWhosePartTheReaderRefusesBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();
    Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});

    try (var sandbox = siteFiles.doneSandbox("r-000000000002")) {
      // The chunk file is not the one `files` fingerprints.
      assertEquals(
          List.of("AE5003 fingerprint_mismatch"), refusal(siteFiles.rollBack("r-000000000001")));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(List.of("r-000000000001"), receiptFiles.receipts());
  }

  // Writes an apply receipt of `applied` whose plan adopts FAR, done and merged with each cell
  // owned by the element.
  private StoredReceipt adoptingReceipt(String element) throws IOException {
    StoredReceipt done = IndexSites.done(site, PLAN, List.of(FAR_CHUNK), RollbackReceipts::applied);
    var store = new ReceiptStore(site);

    return IndexSites.merge(
        site, done, IndexSites.adopting(PLAN, store.request(done), element, List.of(FAR)));
  }

  @Test
  void unmergesTheRecordsOfACellTheApplyAdoptedInAChunkItsRequestDoesNotTouch() throws IOException {
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", FAR), "floor");
    IndexView before = IndexSites.view(site);
    adoptingReceipt("wall");

    // The adoption retired floor's record of FAR and added wall's.
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 1, 1).withUntil(2), IndexRecord.live(FAR, 1, 2, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", FAR)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000002"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    // The rollback reads and unmerges the chunk of `confirm_chunks` as well as those of its
    // request, so floor holds FAR again.
    assertEquals(before.chunks(), IndexSites.view(site).chunks());
    receiptFiles.assertStoreReads();
  }

  // Writes an apply receipt of `applied` whose plan releases `gate`, whose records were in the
  // chunk of FAR, done and merged with each cell owned by floor.
  private StoredReceipt releasingReceipt() throws IOException {
    StoredReceipt done =
        IndexSites.done(site, PLAN, List.of(), List.of(FAR_CHUNK), RollbackReceipts::applied);
    var store = new ReceiptStore(site);

    return IndexSites.merge(
        site,
        done,
        IndexSites.releasing(IndexSites.plan(PLAN, store.request(done), "floor"), List.of("gate")));
  }

  @Test
  void unmergesTheRecordsAReleaseRetiredInAChunkItsRequestDoesNotTouch() throws IOException {
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", FAR), "gate");
    IndexView before = IndexSites.view(site);
    releasingReceipt();

    // The release retired gate's record of FAR, a cell of no request of the second apply.
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 1, 1).withUntil(2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", FAR)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000002"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }

    // The rollback reads and unmerges the chunk of
    // `release_chunks`, so gate holds FAR again and floor's records are gone.
    assertEquals(before.chunks(), IndexSites.view(site).chunks());
    receiptFiles.assertStoreReads();
  }

  @Test
  void declinesAnApplyWhoseReleasedCellALaterApplyOwnsBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", FAR), "gate");
    releasingReceipt();
    // The later apply writes FAR, which is in no request of the second, and owns it, so the index
    // holds a record of it beside the one the release retired.
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", FAR), "wall");

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000002", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000002"));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(
        List.of("r-000000000001", "r-000000000002", "r-000000000003"), receiptFiles.receipts());
  }

  @Test
  void declinesAnApplyWhoseReleasedCellALaterApplyRetiredARecordOfBeforeAnyRequest()
      throws IOException {
    receiptFiles.appliedReceipt(oneCell("minecraft:overworld", FAR), "gate");
    // An element the releasing plan was made without claims FAR beside gate's record, so the plan
    // does not release it and the release leaves its record live.
    claimingReceipt(oneCell("minecraft:overworld", FAR), "wall");
    releasingReceipt();
    // The later apply writes FAR and owns nothing, so it only retires the claim: the cell then has
    // no record with a `since` after the third apply's number, only one with a later `until`.
    var store = new ReceiptStore(site);
    StoredReceipt later = receiptFiles.doneReceipt(oneCell("minecraft:overworld", FAR));
    IndexSites.merge(site, later, IndexSites.unowned(PLAN, store.request(later)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000005")) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000003", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000003"));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void declinesAnIndexOnlyReleaseAfterAnOwnerlessClearLeavesNoIndexEvidence() throws IOException {
    String dimension = "minecraft:overworld";
    receiptFiles.appliedReceipt(oneCell(dimension, FAR), "gate");
    StoredReceipt release = releaseGate(dimension);
    IndexView released = IndexSites.view(site);
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 1, 1).withUntil(release.number())),
        released.records(Chunk.of(dimension, FAR)));

    StoredReceipt clear = clearWithoutOwner(dimension, FAR);
    IndexView cleared = IndexSites.view(site);
    assertEquals(released.chunks(), cleared.chunks());

    configureIndexOnlySandbox();
    RollbackOutcome outcome = siteFiles.rollBack(release.id());

    assertEquals(cleared, IndexSites.view(site), () -> "rollback outcome: " + outcome);
    assertEquals(new RollbackOutcome.Declined(release.id(), Reason.TOUCHED), outcome);
    assertEquals(List.of("r-000000000001", release.id(), clear.id()), receiptFiles.receipts());
  }

  @Test
  void rollsBackAReleaseWhenLaterOwnerlessWritesMissTheRetiredPosition() throws IOException {
    String dimension = "minecraft:overworld";
    receiptFiles.appliedReceipt(oneCell(dimension, FAR), "gate");
    StoredReceipt release = releaseGate(dimension);
    clearWithoutOwner("minecraft:the_nether", FAR);
    clearWithoutOwner(dimension, new Position(17, 0, 0));

    configureIndexOnlySandbox();
    assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack(release.id()));
    assertEquals(
        List.of(IndexRecord.live(FAR, 1, 1, 1)),
        IndexSites.view(site).records(Chunk.of(dimension, FAR)));
  }

  @Test
  void aSupportDependencyTakesPriorityOverAWrittenReleaseCell() throws IOException {
    String dimension = "minecraft:overworld";
    receiptFiles.appliedReceipt(oneCell(dimension, FAR), "gate");
    StoredReceipt release = releasingReceipt();
    StoredReceipt standing =
        mergedStanding(new Position(0, 0, 0), oneCell(dimension, new Position(0, 1, 0)), "torch");
    clearWithoutOwner(dimension, FAR);
    IndexView before = IndexSites.view(site);

    assertEquals(
        new RollbackOutcome.Declined(release.id(), Reason.DEPENDENT, standing.id()),
        siteFiles.rollBack(release.id()));
    assertEquals(before, IndexSites.view(site));
  }

  private StoredReceipt clearWithoutOwner(String dimension, Position at) throws IOException {
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var air = new Content.Plain("minecraft:air", Map.of());
    String plan = "p-0000000000000001";
    StoredReceipt clear =
        IndexSites.done(
            site,
            plan,
            id ->
                new TransactionRequest(
                    plan + ":" + id,
                    dimension,
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, stone, air)))));
    var store = new ReceiptStore(site);
    return IndexSites.merge(site, clear, IndexSites.unowned(plan, store.request(clear)));
  }

  private void configureIndexOnlySandbox() throws IOException {
    siteFiles.write(
        "servers.json",
        """
        {"sandbox":{"key":"sandbox-key","port":25575,"sandbox":true,"sites":["{site}"]}}
        """);
  }

  private StoredReceipt releaseGate(String dimension) throws IOException {
    Path fixture =
        Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory/co-owner-only-release");
    String planId = "p-16e763482cd5b72f";
    var release = (Reading.Accepted<PlanReading.Accepted>) PlanReader.read(fixture, planId);
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                planId, SERVER, dimension, List.of(), List.of(FAR_CHUNK)),
            new ReceiptStore.Review(Optional.empty()));
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    return IndexSites.merge(site, done, IndexSites.releasing(release.value(), List.of("gate"), 1));
  }

  @Test
  void declinesAnApplyWhoseAdoptedCellALaterApplyWroteBeforeAnyRequest() throws IOException {
    var store = new ReceiptStore(site);
    adoptingReceipt("floor");
    // The later apply writes FAR and owns nothing, so it only retires floor's record there. FAR is
    // in no request of the first apply, so only the record's `until` tells that a later apply
    // changed a cell the first adopted.
    StoredReceipt done = receiptFiles.doneReceipt(oneCell("minecraft:overworld", FAR));
    IndexSites.merge(site, done, IndexSites.unowned(PLAN, store.request(done)));

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(List.of("r-000000000001", "r-000000000002"), receiptFiles.receipts());
  }

  @Test
  void leavesALaterApplyTheIndexMergedToTheIndexRecordsWhenItAdoptedAnotherCell()
      throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    // The later apply adopted a cell of the same chunk that is in no request of the first, and its
    // merge put a record of it in the index, so the index's record decides by cell, not by chunk.
    StoredReceipt done =
        IndexSites.done(site, PLAN, List.of(NEAR_CHUNK), oneCell("minecraft:overworld", FAR));
    IndexSites.merge(
        site,
        done,
        IndexSites.adopting(PLAN, store.request(done), "wall", List.of(new Position(5, 0, 5))));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
  }

  // Writes an apply receipt that is done and not merged, whose block stands on the support,
  // outside its request.
  private StoredReceipt doneStanding(Position support, ReceiptStore.RequestBuilder request)
      throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                PLAN, SERVER, List.of(), List.of(), List.of(support), Optional.empty()),
            request);

    return store.complete(prepared, done(prepared, 1728003));
  }

  // Writes an apply receipt that is done and merged, whose block stands on the support, outside its
  // request, with each cell owned by the element.
  private StoredReceipt mergedStanding(
      Position support, ReceiptStore.RequestBuilder request, String element) throws IOException {
    StoredReceipt done = doneStanding(support, request);

    return IndexSites.merge(
        site, done, IndexSites.plan(PLAN, new ReceiptStore(site).request(done), element));
  }

  @Test
  void declinesAnApplyWhoseCellsALaterApplyPlacedBlocksOnBeforeAnyRequest() throws IOException {
    receiptFiles.appliedReceipt();
    // Two later applies, each merged: one whose block above [1, 0, 0] stands on it, and one whose
    // block above [0, 0, 0] stands on that. The finding is placed at the lowest.
    mergedStanding(
        new Position(1, 0, 0), oneCell("minecraft:overworld", new Position(1, 1, 0)), "first");
    mergedStanding(
        new Position(0, 0, 0), oneCell("minecraft:overworld", new Position(0, 1, 0)), "second");

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.DEPENDENT, "r-000000000002"),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
    assertEquals(
        List.of("r-000000000001", "r-000000000002", "r-000000000003"), receiptFiles.receipts());
  }

  @Test
  void rollsBackAnApplyOnceTheLaterApplyThatStandsOnItIsRolledBack() throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    // A torch on the first cell of the wall, applied and merged after the wall.
    StoredReceipt torch =
        doneStanding(new Position(0, 0, 0), oneCell("minecraft:overworld", new Position(0, 1, 0)));
    IndexSites.merge(site, torch, IndexSites.plan(PLAN, store.request(torch), "torch"));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003", 1)) {
      // The torch's support holds the wall back, placed at the torch's receipt.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.DEPENDENT, "r-000000000002"),
          siteFiles.rollBack("r-000000000001"));
      assertEquals(List.of(), sandbox.requests());

      // The torch's rollback goes ahead, and its receipt is then rolled back.
      RollbackOutcome torchRollback = siteFiles.rollBack("r-000000000002");

      assertInstanceOf(RollbackOutcome.RolledBack.class, torchRollback, torchRollback::toString);
    }

    try (var sandbox = siteFiles.doneSandbox("r-000000000004")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
    receiptFiles.assertStoreReads();
  }

  @Test
  void rollsBackAnApplyWhenNoStandingLaterApplyPlacedABlockOnItsCells() throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    // A block on [0, 0, 0] that was never placed, one on the same position of another dimension,
    // and one on a cell outside the first apply's request are none of them a dependent.
    StoredReceipt failed =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                PLAN,
                SERVER,
                List.of(),
                List.of(),
                List.of(new Position(0, 0, 0)),
                Optional.empty()),
            oneCell("minecraft:overworld", new Position(0, 1, 0)));
    store.complete(failed, new StoredReceipt.Status.FailedUnanswered());
    mergedStanding(
        new Position(0, 0, 0), oneCell("minecraft:the_nether", new Position(0, 1, 0)), "nether");
    mergedStanding(
        new Position(5, 0, 5), oneCell("minecraft:overworld", new Position(5, 1, 5)), "far");

    try (var sandbox = siteFiles.doneSandbox("r-000000000005")) {
      assertInstanceOf(RollbackOutcome.RolledBack.class, siteFiles.rollBack("r-000000000001"));
      assertEquals(1, sandbox.requests().stream().filter(r -> r.startsWith("POST ")).count());
    }
  }

  @Test
  void declinesAsTouchedBeforeDependentWhenALaterApplyIsBoth() throws IOException {
    receiptFiles.appliedReceipt();
    // A later apply that writes [2, 0, 0], a cell of the wall, and whose block stands on [0, 0, 0],
    // another cell of it.
    mergedStanding(
        new Position(0, 0, 0), oneCell("minecraft:overworld", new Position(2, 0, 0)), "torch");

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // A later apply that wrote the cell comes before one that depends on it.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void declinesAsTouchedBeforeAcceptedWhenTheIndexHoldsBoth() throws IOException {
    var store = new ReceiptStore(site);
    receiptFiles.appliedReceipt();
    // A later apply whose plan adopts [1, 0, 0] and writes a cell elsewhere: its merge retires the
    // first apply's record there.
    StoredReceipt later =
        IndexSites.done(site, PLAN, List.of(NEAR_CHUNK), oneCell("minecraft:overworld", FAR));
    IndexSites.merge(
        site,
        later,
        IndexSites.adopting(PLAN, store.request(later), "wall", List.of(new Position(1, 0, 0))));
    // An acceptance of drift then retired the first apply's record at [0, 0, 0].
    IndexView view = IndexSites.view(site);
    Chunk chunk = Chunk.of("minecraft:overworld", new Position(0, 0, 0));
    IndexRecord drifted =
        view.chunks().get(chunk.path()).stream()
            .filter(record -> record.position().equals(new Position(0, 0, 0)))
            .findFirst()
            .orElseThrow();
    IndexChange change =
        IndexChange.accept(view, new TreeMap<>(Map.of(chunk.path(), List.of(drifted))));
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var acceptance =
        new IndexAcceptance(
            Fingerprint.of(change.manifest().bytes()).text(),
            "minecraft:overworld",
            view.manifest().receipt(),
            List.of(
                new IndexAcceptance.Accepted(
                    new Position(0, 0, 0),
                    List.of(),
                    "floor",
                    stone,
                    air,
                    "core:base",
                    "r-000000000001")),
            "sha256:" + "a".repeat(64),
            1728700);

    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      var current = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
      IndexFiles.accept(lock, site, store, current, change, IndexAcceptance.path(1), acceptance);
    }

    assertTrue(IndexSites.view(site).accepted("r-000000000001"));

    try (var sandbox = siteFiles.doneSandbox("r-000000000003")) {
      // Both hold, and a later record comes before an accepted drift.
      assertEquals(
          new RollbackOutcome.Declined("r-000000000001", Reason.TOUCHED),
          siteFiles.rollBack("r-000000000001"));

      assertEquals(List.of(), sandbox.requests());
    }
  }
}
