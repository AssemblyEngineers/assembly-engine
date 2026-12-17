package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyIndexes.indexHolding;
import static org.assemblyengine.engine.apply.ApplyPlans.SITE;
import static org.assemblyengine.engine.apply.ApplyProtections.box;
import static org.assemblyengine.engine.apply.ApplyProtections.protections;
import static org.assemblyengine.engine.apply.ApplyReplies.described;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.placed;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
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

/// Pins ownership-index checks, merges, recovery, and releases under the apply lock.
class ApplyOwnershipIndexTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;
  private ApplyReceipts receipts;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);
    receipts = new ApplyReceipts(files);
    planId = plans.plan("minecraft:stone");
  }

  // Applies the plan to a sandbox that agrees with the live server, and checks that a refusal asked
  // for no registry, published no protection list and wrote no receipt: each ownership check comes
  // before the protections check and the family check.
  private ApplyOutcome applyRefusedBeforeTheFamilyCheck(int number) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(number), 2, 202, 2, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts/" + id(number))));

      return outcome;
    }
  }

  @Test
  void mergesTheDoneApplyIntoTheIndexAndGivesTheReceiptTheManifestsFingerprint()
      throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));

    // Each cell of the floor gets a live record of its owner, under the ids the counters give.
    IndexView view = IndexSites.view(site);
    assertEquals(Map.of("floor", 1), view.manifest().elements());
    assertEquals(
        Map.of("core:base", new IndexManifest.Role("body", 1, false)), view.manifest().roles());
    assertEquals(2, view.manifest().nextElement());
    assertEquals(2, view.manifest().nextRole());
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 1),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 1)),
        view.records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));

    // The receipt keeps the manifest the merge wrote, and the change is no longer pending.
    String after = Fingerprint.of(Files.readAllBytes(site.resolve("index/manifest.json"))).text();
    assertEquals("r-000000000001", view.manifest().receipt());
    assertTrue(files.receipt("r-000000000001").contains("\"after\":\"" + after + "\""));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertTrue(Files.exists(site.resolve(".ae/index/lock")));
  }

  @Test
  void retiresTheRecordsAnEarlierApplyOfTheSameCellsMergedAndGivesNoNewId() throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));

    // The first apply's records are tombstones until the second, which owns the cells now.
    IndexView view = IndexSites.view(site);
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 2)),
        view.records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    assertEquals(2, view.manifest().nextElement());
    assertEquals(2, view.manifest().nextRole());
    assertEquals("r-000000000002", view.manifest().receipt());
  }

  @Test
  void refusesAPlanWhoseRoleTheIndexHoldsWithAnotherClassBeforeTheFamilyCheck() throws IOException {
    indexHolding(site, planId, new IndexManifest.Role("edge", 1, false));

    assertEquals(List.of("AE5002 role_changed"), refusal(applyRefusedBeforeTheFamilyCheck(2)));
  }

  @Test
  void refusesAPlanWhoseRoleTheIndexHoldsScopedBeforeTheFamilyCheck() throws IOException {
    indexHolding(site, planId, new IndexManifest.Role("body", 1, true));

    assertEquals(List.of("AE5002 role_changed"), refusal(applyRefusedBeforeTheFamilyCheck(2)));
  }

  @Test
  void refusesAPlanWhoseRoleChangedBeforeItReadsTheProtectionsFile() throws IOException {
    indexHolding(site, planId, new IndexManifest.Role("edge", 1, false));

    // Each file would refuse the apply by itself: one protects the floor's cell [1, 0, 0], the
    // other is not canonical.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("protected", protections(box("[1,0,0]", "[1,0,0]")));
    files.put("not_canonical", "{ \"protections\": [] }");

    for (var file : files.entrySet()) {
      Files.writeString(
          site.resolve(".ae/protections.json"), file.getValue(), StandardCharsets.UTF_8);

      // The index checks come before the protections check, and the first refusal is reported.
      assertEquals(
          List.of("AE5002 role_changed"),
          refusal(applyRefusedBeforeTheFamilyCheck(2)),
          file.getKey());
    }
  }

  @Test
  void appliesAPlanWhoseRoleTheIndexHoldsWithTheSameClassAndScopedFlag() throws IOException {
    indexHolding(site, planId, new IndexManifest.Role("body", 1, false));

    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));

    // The role keeps its id, so no new one is given.
    IndexManifest manifest = IndexSites.view(site).manifest();
    assertEquals(Map.of("core:base", new IndexManifest.Role("body", 1, false)), manifest.roles());
    assertEquals(2, manifest.nextRole());
    assertEquals(Map.of("floor", 1), manifest.elements());
  }

  @Test
  void completesAMergeAStopLeftAfterPendingJsonUnderTheLockBeforeItReconciles() throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));

    // A stop after `pending.json` reached its place and before the receipt gained its `index`:
    // the change's files are staged, and the receipt is done without `index`.
    String chunk = "minecraft/overworld/r.0.0/c.0.0.own";
    byte[] manifest = Files.readAllBytes(site.resolve("index/manifest.json"));
    byte[] records = Files.readAllBytes(site.resolve("index/" + chunk));
    String after = Fingerprint.of(manifest).text();

    for (byte[] bytes : List.of(manifest, records)) {
      Path staged =
          site.resolve(
              ".ae/index/staged/" + Fingerprint.of(bytes).text().substring("sha256:".length()));
      Files.createDirectories(staged.getParent());
      Files.write(staged, bytes);
    }

    files.write(
        ".ae/index/pending.json",
        "{\"after\":\""
            + after
            + "\",\"files\":{\"manifest.json\":\""
            + after
            + "\",\""
            + chunk
            + "\":\""
            + Fingerprint.of(records).text()
            + "\"},\"receipt\":\"r-000000000001\"}");
    files.write(
        "receipts/r-000000000001/receipt.json",
        files.receipt("r-000000000001").replace("\"index\":{\"after\":\"" + after + "\"},", ""));

    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));

    // The change is completed before the store is reconciled, so
    // the first receipt is merged once and the second retires its records.
    assertTrue(files.receipt("r-000000000001").contains("\"index\":{\"after\":\"" + after + "\"}"));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(0, 0, 0), 1, 1, 2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 1).withUntil(2),
            IndexRecord.live(new Position(1, 0, 0), 1, 1, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
  }

  @Test
  void refusesAPartOfTheIndexThatTheReaderRefusesBeforeTheFamilyCheck() throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));
    Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});

    assertEquals(
        List.of("AE5003 fingerprint_mismatch"), refusal(applyRefusedBeforeTheFamilyCheck(2)));
  }

  // Overwrites the index's record file of the chunk at the origin with bytes the manifest does not
  // list, as a
  // change by another process would, so a read of it refuses.
  private void breakTheIndexChunk() {
    try {
      Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.0.0.own"), new byte[] {1, 2, 3});
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void refusesAnIndexThatBreaksWhileTheTransactionRunsAndLeavesTheReceiptDoneWithoutIndex()
      throws IOException {
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 1));

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(1728003)));

      // The index is whole when the apply reads it before the request and broken when the done
      // receipt is merged.
      sandbox.observing(request -> {
        if (request.equals("POST /v1/transactions")) {
          breakTheIndexChunk();
        }
      });

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5003 fingerprint_mismatch"), refusal(outcome));
      assertEquals(1, sandbox.posted().size());
      assertTrue(files.receipt(id(2)).contains("\"state\":\"done\""), files.receipt(id(2)));
      assertFalse(files.receipt(id(2)).contains("\"index\""), files.receipt(id(2)));
    }
  }

  @Test
  void refusesAnIndexOnlyApplyWhoseIndexBreaksBeforeTheMergeAndLeavesTheReceiptDoneWithoutIndex()
      throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");

    // Planned after the index holds `gate` and without the floor, so the plan only releases.
    Files.delete(site.resolve("floor.ae"));
    planId = plans.publish();
    var plan = files.readPlan(planId);

    assertEquals(List.of("gate"), plan.releases().names());
    assertTrue(plan.cells().units().isEmpty());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // An index-only apply sends no submission, so this answer is never used.
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728003)));

      // The index is whole when the apply reads it, and broken by the time the receipt is merged.
      sandbox.observing(request -> {
        if (request.equals("GET /v1/registry")) {
          breakTheIndexChunk();
        }
      });

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5003 fingerprint_mismatch"), refusal(outcome));
      assertEquals(List.of(), sandbox.posted());
      assertTrue(files.receipt(id(2)).contains("\"state\":\"done\""), files.receipt(id(2)));
      assertFalse(files.receipt(id(2)).contains("\"index\""), files.receipt(id(2)));
    }
  }

  @Test
  void publishesTheSitesListForAnIndexOnlyApplyBeforeItPreparesTheReceipt() throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");

    // Planned without the floor, so the plan only releases and holds no unit.
    Files.delete(site.resolve("floor.ae"));
    planId = plans.publish();
    assertTrue(files.readPlan(planId).cells().units().isEmpty());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728003)));
      var receiptWhenPublished = new AtomicBoolean(true);
      sandbox.observing(request -> {
        if (request.equals("PUT /v1/protections")) {
          receiptWhenPublished.set(Files.exists(site.resolve("receipts/" + id(2))));
        }
      });

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertEquals(
          List.of(ApplyProtections.published(ApplyReplies.PROTECTION_VERSION + 1)),
          sandbox.putText());
      assertFalse(receiptWhenPublished.get());
      assertEquals(List.of(), sandbox.posted());
      assertTrue(files.receipt(id(2)).contains("\"state\":\"done\""), files.receipt(id(2)));
    }
  }

  @Test
  void aDryRunOfAnIndexOnlyPlanPublishesNoListAndChangesNoFile() throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");

    // Planned without the floor, so the plan only releases and holds no unit.
    Files.delete(site.resolve("floor.ae"));
    planId = plans.publish();
    assertTrue(files.readPlan(planId).cells().units().isEmpty());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728003)));
      Map<String, String> before = files.files();

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(new ApplyOutcome.Rehearsed(planId, 0), outcome);
      assertEquals(List.of(), sandbox.putText());
      assertEquals(before, files.files());
    }
  }

  // Gives the site a done apply receipt of the one cell, merged into the index with the cell owned
  // by the element.
  private void indexOwning(Position at, String element) throws IOException {
    StoredReceipt done = receiptAt("minecraft:overworld", at);
    IndexSites.merge(
        site, done, IndexSites.plan(planId, new ReceiptStore(site).request(done), element));
  }

  private StoredReceipt receiptAt(String dimension, Position at) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    return IndexSites.done(
        site,
        planId,
        id ->
            new TransactionRequest(
                planId + ":" + id,
                dimension,
                1728600,
                Map.of(),
                List.of(List.of(new Cell(at, air, stone)))));
  }

  @Test
  void refusesAPlanThatWritesACellTheIndexHoldsForAnElementTheSiteNoLongerHas() throws IOException {
    indexOwning(new Position(1, 0, 0), "gate");

    // An empty list, and two that would each refuse the apply by themselves: one protects the
    // floor's cell [1, 0, 0], the other is not canonical.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("none", protections());
    files.put("protected", protections(box("[1,0,0]", "[1,0,0]")));
    files.put("not_canonical", "{ \"protections\": [] }");

    for (var file : files.entrySet()) {
      Files.writeString(
          site.resolve(".ae/protections.json"), file.getValue(), StandardCharsets.UTF_8);

      // The site no longer has `gate`, so writing its cell is a conflict, refused before the
      // protections check and the family check.
      assertEquals(
          List.of("AE5002 owned"), refusal(applyRefusedBeforeTheFamilyCheck(2)), file.getKey());
    }
  }

  @Test
  void reportsARoleChangedBeforeACellTheIndexHoldsForAnElementTheSiteNoLongerHas()
      throws IOException {
    // The index holds the floor's cell [1, 0, 0] for `gate`, which the site no longer has, and
    // holds the role `core:base` with another class, so the plan breaks both checks.
    indexOwning(new Position(1, 0, 0), "gate");
    IndexManifest held = IndexSites.view(site).manifest();
    var roles = new TreeMap<>(held.roles());
    roles.put("core:base", new IndexManifest.Role("edge", 1, false));
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    StoredReceipt later =
        IndexSites.done(
            site,
            planId,
            id ->
                new TransactionRequest(
                    planId + ":" + id,
                    "minecraft:overworld",
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(new Position(5, 0, 0), air, stone)))));
    IndexSites.hold(
        site,
        later,
        new IndexManifest(
            held.elements(), roles, held.nextElement(), held.nextRole(), held.files(), ""));

    // The role comes first.
    assertEquals(List.of("AE5002 role_changed"), refusal(applyRefusedBeforeTheFamilyCheck(3)));
  }

  @Test
  void appliesAPlanWhoseCellsTheIndexHoldsOnlyForAnElementOfItsSite() throws IOException {
    indexOwning(new Position(1, 0, 0), "floor");

    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));
  }

  @Test
  void appliesAPlanThatTouchesNoCellTheIndexHoldsForAnElementTheSiteNoLongerHas()
      throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");

    // `gate`'s record is in the plan's chunk but at a cell the plan neither writes nor adopts.
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));
    assertEquals(
        IndexRecord.live(new Position(5, 0, 0), 1, 1, 1),
        IndexSites.view(site)
            .records(Chunk.of("minecraft:overworld", new Position(0, 0, 0)))
            .getLast());
  }

  @Test
  void releasesTheRecordsOfAnElementTheSiteNoLongerHasAtAnyCellAndKeepsTheirChunksInTheReceipt()
      throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");
    indexOwning(new Position(40, 3, 40), "gate");

    // Planned after the index holds `gate`, so the plan releases it.
    planId = plans.publish();
    assertEquals(List.of("gate"), files.readPlan(planId).releases().names());

    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 3));

    // The receipt keeps the two chunks that held gate's records, ascending, and has no confirm
    // cell to keep.
    String receipt = files.receipt(id(3));
    assertTrue(receipt.contains("\"release_chunks\":[[0,0],[2,2]]"), receipt);
    assertFalse(receipt.contains("confirm_chunks"), receipt);

    // Both of gate's records end with the receipt's number, though the plan writes
    // neither cell, and the floor's cells get records of their own.
    IndexView view = IndexSites.view(site);
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 2, 3),
            IndexRecord.live(new Position(1, 0, 0), 1, 2, 3),
            IndexRecord.live(new Position(5, 0, 0), 1, 1, 1).withUntil(3)),
        view.records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
    assertEquals(
        List.of(IndexRecord.live(new Position(40, 3, 40), 1, 1, 2).withUntil(3)),
        view.records(Chunk.of("minecraft:overworld", new Position(40, 3, 40))));
    assertEquals(Map.of("floor", 2, "gate", 1), view.manifest().elements());
    assertEquals(id(3), view.manifest().receipt());
  }

  @Test
  void keepsTheReleaseChunksOnceEachInAscendingOrderOfCxAndThenCz() throws IOException {
    // Chunks [1, 0] and [0, 1]: sorted by cz and then cx they would be the other way round.
    indexOwning(new Position(20, 0, 0), "gate");
    indexOwning(new Position(0, 0, 20), "gate");
    planId = plans.publish();

    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 3));

    assertTrue(
        files.receipt(id(3)).contains("\"release_chunks\":[[0,1],[1,0]]"), files.receipt(id(3)));
  }

  @Test
  void mergesTheReleaseOfADoneReceiptWithoutIndexInTheChunksItsReceiptKeeps() throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.publish();

    // The earlier apply of the releasing plan stopped between its answer and its merge. Its receipt
    // keeps the chunk of `gate`'s record, which is no chunk of the plan's cells.
    IndexSites.done(
        site,
        planId,
        List.of(),
        List.of(new StoredReceipt.ConfirmChunk(2, 2)),
        receipts.planRequest(planId, planId));

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(3), 2, 202, 2, new Progress.Done(3)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
    }

    // Reconciliation merges the receipt as its apply would have, so
    // the record in the chunk the plan does not touch ends with that receipt's number.
    assertEquals(
        List.of(IndexRecord.live(new Position(40, 3, 40), 1, 1, 1).withUntil(2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(40, 3, 40))));
  }

  @Test
  void refusesRecoveryWhenTheReceiptOmitsAReleaseChunkOutsideTheWrites() throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");
    var far = new Position(40, 3, 40);
    StoredReceipt claim = receiptAt("minecraft:overworld", far);
    IndexSites.merge(
        site,
        claim,
        IndexSites.claiming(planId, new ReceiptStore(site).request(claim), "gate", "core:glaze"));
    planId = plans.publish();
    IndexSites.done(
        site,
        planId,
        List.of(),
        List.of(new StoredReceipt.ConfirmChunk(0, 0)),
        receipts.planRequest(planId, planId));

    assertRecoveryRefused(3);

    assertEquals(
        List.of(IndexRecord.live(far, 2, 1, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", far)));
  }

  @Test
  void refusesRecoveryWhenTheReceiptIncludesAChunkWithoutARelease() throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.publish();
    IndexSites.done(
        site,
        planId,
        List.of(),
        List.of(new StoredReceipt.ConfirmChunk(0, 0), new StoredReceipt.ConfirmChunk(2, 2)),
        receipts.planRequest(planId, planId));

    assertRecoveryRefused(2);
  }

  @Test
  void refusesRecoveryWhenARecordedChunkHasOwnershipNewerThanTheReleaseCutoff() throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.publish();
    indexOwning(new Position(41, 3, 40), "gate");
    IndexSites.done(
        site,
        planId,
        List.of(),
        List.of(new StoredReceipt.ConfirmChunk(2, 2)),
        receipts.planRequest(planId, planId));

    assertRecoveryRefused(3);
  }

  @Test
  void refusesRecoveryWhenTheReceiptOmitsAConfirmationChunk() throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.planAdoptingFloor();
    IndexSites.done(
        site,
        planId,
        List.of(),
        List.of(new StoredReceipt.ConfirmChunk(2, 2)),
        receipts.planRequest(planId, planId));

    assertRecoveryRefused(2);
  }

  @Test
  void refusesRecoveryOfAnUnsentReceiptForAnEmptyPlan() throws IOException {
    files.write("floor.ae", "");
    planId = plans.publish();
    var store = new ReceiptStore(site);
    StoredReceipt prepared = prepareIndexOnly(store, List.of());
    store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    assertRecoveryRefused(1);
  }

  @Test
  void recoversIndexOnlyReleasesWithinTheSelectedDimension() throws IOException {
    var far = new Position(40, 3, 40);
    indexOwning(far, "gate");
    var store = new ReceiptStore(site);
    StoredReceipt nether = receiptAt("minecraft:the_nether", far);
    IndexSites.merge(site, nether, IndexSites.plan(planId, store.request(nether), "gate"));

    files.write("floor.ae", "");
    planId = plans.publish();
    prepareIndexOnly(store, List.of(new StoredReceipt.ConfirmChunk(2, 2)));
    assertEquals(
        new RollbackOutcome.Declined(id(4), RollbackOutcome.Reason.UNKNOWN_RECEIPT),
        recoverBeforeRollback(4));

    // The recorded scope can be empty on a repeat apply of the same release plan.
    prepareIndexOnly(store, List.of());
    assertEquals(
        new RollbackOutcome.Declined(id(5), RollbackOutcome.Reason.UNKNOWN_RECEIPT),
        recoverBeforeRollback(5));
    IndexView view = IndexSites.view(site);
    assertEquals(id(4), view.manifest().receipt());
    assertEquals(
        List.of(IndexRecord.live(far, 1, 1, 1).withUntil(3)),
        view.records(Chunk.of("minecraft:overworld", far)));
    assertEquals(
        List.of(IndexRecord.live(far, 1, 1, 2)),
        view.records(Chunk.of("minecraft:the_nether", far)));
  }

  private StoredReceipt prepareIndexOnly(
      ReceiptStore store, List<StoredReceipt.ConfirmChunk> releaseChunks) throws IOException {
    return store.prepareIndexOnly(
        new ReceiptStore.IndexOnlyInputs(
            planId, "sandbox", "minecraft:overworld", List.of(), releaseChunks),
        new ReceiptStore.Review(Optional.empty()));
  }

  private void assertRecoveryRefused(int number) throws IOException {
    Map<String, String> before = files.files();
    RollbackOutcome outcome = recoverBeforeRollback(number + 1);
    var findings = assertInstanceOf(RollbackOutcome.Refused.class, outcome).findings();
    assertEquals(List.of("AE6014 wrong_plan"), described(findings));
    assertEquals(new Place.WholeFile("receipts/" + id(number)), findings.getFirst().place());
    // The lock is created even if no apply has written an index yet.
    var after = new TreeMap<>(files.files());
    if (!before.containsKey(".ae/index/lock")) {
      after.remove(".ae/index/lock");
    }
    assertEquals(before, after);
  }

  // Rolling back an unknown receipt runs recovery but makes no index changes of its own.
  private RollbackOutcome recoverBeforeRollback(int unknown) throws IOException {
    return new Rollbacker(site).rollBack(id(unknown), "servers.json", "sandbox");
  }

  @Test
  void unmergesTheRecordsAReleaseRetiredInTheChunksItsReceiptKeepsWhenAStopLeftTheRollbackDone()
      throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.publish();
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));
    var store = new ReceiptStore(site);
    StoredReceipt applied = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value().get(1);
    Chunk far = Chunk.of("minecraft:overworld", new Position(40, 3, 40));
    assertEquals(
        List.of(IndexRecord.live(new Position(40, 3, 40), 1, 1, 1).withUntil(2)),
        IndexSites.view(site).records(far));

    // The rollback of the release ended `done` and a stop came before its unmerge: its receipt has
    // no `index` and the receipt it names is still `done`.
    StoredReceipt rollback = store.prepareRollback(applied, "sandbox", 1728600, Map.of());
    var done =
        new TransactionState(
            rollback.sentRequest().key(),
            new TransactionState.Request.Recorded(rollback.requestFingerprint()),
            rollback.request().cellCount(),
            rollback.request().cellCount(),
            new Progress.Done(5));
    store.complete(rollback, new StoredReceipt.Status.Done(done));
    List<StoredReceipt> held = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();

    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      assertInstanceOf(
          Outcome.Done.class, new Reconciler(site, lock, store, "servers.json").run(held));
    }

    // Reconciliation reads and unmerges the chunk of
    // `release_chunks`, which is no chunk of the request, so gate's record there is live again.
    assertEquals(
        List.of(IndexRecord.live(new Position(40, 3, 40), 1, 1, 1)),
        IndexSites.view(site).records(far));
  }

  @Test
  void refusesAPlanThatReleasesAnElementWhoseRecordsTheIndexGainedAfterThePlanWasMade()
      throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");

    // Planned while the index reaches r-1, so the plan releases `gate` through r-1.
    planId = plans.publish();
    var plan = files.readPlan(planId);

    assertEquals(List.of("gate"), plan.releases().names());
    assertEquals(1, plan.releases().through());

    // Another apply gives `gate` a record at a cell this plan never saw.
    indexOwning(new Position(40, 3, 40), "gate");

    // Refused before the family check, with nothing sent and no receipt prepared.
    ApplyOutcome outcome = applyRefusedBeforeTheFamilyCheck(3);

    assertEquals(List.of("AE5002 released_since"), refusal(outcome));
    assertEquals(List.of(".ae/plans/" + planId), placed(outcome));
    assertEquals(
        List.of(IndexRecord.live(new Position(40, 3, 40), 1, 1, 2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(40, 3, 40))));
  }

  @Test
  void keepsNoReleaseChunkWhenTheReleasedElementHoldsNoLiveRecordAnyMore() throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");
    planId = plans.publish();
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 2));
    assertTrue(files.receipt(id(2)).contains("\"release_chunks\":[[0,0]]"));

    // The plan still names `gate`, whose name the table keeps, but nothing of it is live.
    assertInstanceOf(ApplyOutcome.Applied.class, servers.applyDone(plans.registry, planId, 3));

    assertFalse(files.receipt(id(3)).contains("release_chunks"), files.receipt(id(3)));
    assertEquals(
        IndexRecord.live(new Position(5, 0, 0), 1, 1, 1).withUntil(2),
        IndexSites.view(site)
            .records(Chunk.of("minecraft:overworld", new Position(0, 0, 0)))
            .getLast());
  }

  @Test
  void refusesAPlanWithReleasesWhenAChunkFileOfItsDimensionOutsideItsCellsIsBroken()
      throws IOException {
    indexOwning(new Position(40, 3, 40), "gate");
    planId = plans.publish();
    Files.write(site.resolve("index/minecraft/overworld/r.0.0/c.2.2.own"), new byte[] {1, 2, 3});

    // The plan's own chunk is whole, but the releases are found in every chunk file.
    assertEquals(
        List.of("AE5003 fingerprint_mismatch"), refusal(applyRefusedBeforeTheFamilyCheck(2)));
  }

  @Test
  void keepsTheReleaseChunksInTheReceiptOfTheFirstStageAndMergesTheReleaseWithItAlone()
      throws IOException {
    indexOwning(new Position(5, 0, 0), "gate");
    planId = plans.planInTwoStages();

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728003)),
          ApplyReplies.state(planId + ":" + id(3), 1, 202, 1, new Progress.Done(1728004)));

      assertInstanceOf(ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
    }

    // Stage 0's receipt has the chunk, stage 1's has none, and gate's record ends
    // with the first stage's number.
    assertTrue(files.receipt(id(2)).contains("\"release_chunks\":[[0,0]]"), files.receipt(id(2)));
    assertFalse(files.receipt(id(3)).contains("release_chunks"), files.receipt(id(3)));
    assertEquals(
        List.of(
            IndexRecord.live(new Position(0, 0, 0), 1, 2, 2),
            IndexRecord.live(new Position(1, 0, 0), 1, 2, 3),
            IndexRecord.live(new Position(5, 0, 0), 1, 1, 1).withUntil(2)),
        IndexSites.view(site).records(Chunk.of("minecraft:overworld", new Position(0, 0, 0))));
  }

  @Test
  void refusesAPlanWhoseDimensionCannotBeDirectoriesOfTheIndexAfterTheStoreIsRead()
      throws IOException {
    files.write("site.ae", SITE.replace("minecraft:overworld", "minecraft:a/../b"));
    planId = plans.publish("minecraft:air", "minecraft:a/../b");

    assertEquals(List.of("AE5002 dimension_path"), refusal(applyRefusedBeforeTheFamilyCheck(1)));

    // A store the reader refuses is refused first, under the lock.
    files.write("receipts/notes.txt", "x");

    assertEquals(List.of("AE6008 wrong_files"), refusal(applyRefusedBeforeTheFamilyCheck(1)));
    assertTrue(Files.exists(site.resolve(".ae/index/lock")));
  }
}
