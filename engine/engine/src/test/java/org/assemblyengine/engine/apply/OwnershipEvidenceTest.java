package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DiffOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.DriftAccepted;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins claim coverage, timing and acceptance evidence across check and index diff.
class OwnershipEvidenceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String FIRST = "r-000000000001";
  private static final String SECOND = "r-000000000002";
  private static final String PLAN = "p-992437b4bcb6525f";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TempDir Path site;

  @Test
  void aPartlyClaimedBuildCanLandWhileDriftStillNeedsEvidenceOfTheClaims() throws IOException {
    DamagedPlans.copyTree(FIXTURES.resolve("plan-directory/door-and-floor-removed"), site);
    DamagedPlans.copyTree(
        FIXTURES.resolve("receipt/doorway-twice-claimed/receipts"), site.resolve("receipts"));
    DamagedPlans.copyTree(FIXTURES.resolve("index/merged-claim/index"), site.resolve("index"));
    Snapshot held =
        readSnapshot("fd3bebf6fc184bdbd298d5ea534a65296783782e7d2c11714e4de79076ecfbc7");
    var atFinish =
        new Snapshot(
            held.dimension(), 1728003, held.minY(), held.height(), held.box(), held.chunks());
    DigestPrefix boundary = store(atFinish);
    var verifier = new Verifier(site);
    var drift = new DriftJudge(site);
    var landed =
        new Verification.Landed(PLAN, List.of(), Optional.of(new Verification.Claims(2, 1)));

    assertEquals(landed, verifier.verify(FIRST, boundary));
    assertEquals(
        new DiffOutcome.NotChecked(
            new Finding.Named(
                Code.INDEX_DRIFT,
                Cause.EARLY_SNAPSHOT,
                new Place.WholeFile("receipts/" + FIRST),
                FIRST)),
        drift.diff(boundary));

    DigestPrefix after = store(held);
    assertEquals(landed, verifier.verify(FIRST, after));
    // The two cells the build check set aside differ from the claim receipt's writes.
    assertEquals(new DiffOutcome.Drifted(2, 3, List.of(SECOND), 0), drift.diff(after));
  }

  @Test
  void aScopedClaimStillRetainsTheBuildAfterItsCoOwnerIsReleased() throws IOException {
    Path fixture = FIXTURES.resolve("plan-directory/one-box");
    Path gone = site.resolve("gone.ae");
    Files.copy(fixture.resolve("site.ae"), site.resolve("site.ae"));
    Files.copy(fixture.resolve("floor.ae"), site.resolve("floor.ae"));
    String coOwnerDesign = Files.readString(fixture.resolve("floor.ae")).replace("floor", "gone");
    Files.writeString(gone, coOwnerDesign);

    PlanReading.Accepted plan = coOwnedFloor(fixture);
    var store = new ReceiptStore(site);
    StoredReceipt build =
        IndexSites.done(
            site,
            plan.planId(),
            id ->
                new TransactionRequest(
                    plan.planId() + ":" + id,
                    plan.dimension(),
                    1728600,
                    Map.of(),
                    plan.cells().units()));
    IndexSites.merge(site, build, plan);
    Position at = plan.cells().units().getFirst().getFirst().at();
    var world = new WorldImage(planSnapshot(fixture, plan));
    world.execute(store.request(build));
    world.execute(overlay(plan.dimension(), at));
    DigestPrefix snapshot = store(world.snapshot(1728100));
    var verifier = new Verifier(site);
    var claimed =
        new Verification.Landed(
            plan.planId(), List.of(), Optional.of(new Verification.Claims(1, 255)));
    assertEquals(claimed, verifier.verify(build.id(), snapshot));

    Files.delete(gone);
    StoredReceipt release = releaseCoOwner(plan.dimension());
    List<IndexRecord> records = IndexSites.view(site).records(Chunk.of(plan.dimension(), at));
    assertEquals(
        List.of(IndexRecord.live(at, 1, 1, release.number()), IndexRecord.live(at, 2, 3, 2)),
        records.stream()
            .filter(record -> record.position().equals(at) && record.isLive())
            .toList());
    assertEquals(new DiffOutcome.Agrees(256), new DriftJudge(site).diff(snapshot));
    Verification changedDesign = verifier.verify(build.id(), snapshot);
    Files.writeString(gone, coOwnerDesign);
    Verification restoredDesign = verifier.verify(build.id(), snapshot);

    assertAll(
        () -> assertEquals(claimed, restoredDesign),
        () ->
            assertEquals(
                new Verification.NotChecked(
                    List.of(
                        new Finding.Named(
                            Code.CHECK_BUILD,
                            Cause.DESIGNS_CHANGED,
                            new Place.WholeFile("receipts/" + build.id()),
                            build.id()))),
                changedDesign));
  }

  /// Publish the fixture's floor with a co-owner at the cell the claim will cover.
  private PlanReading.Accepted coOwnedFloor(Path fixture) throws IOException {
    Path source = fixture.resolve(PlanPaths.directory("p-fa33de085ac59a25"));
    String chunk = "cells/c.0.0.json";
    var cells = new ArrayList<>(((JsonArray) json(source.resolve(chunk))).elements());
    var first = new TreeMap<>(((JsonObject) cells.getFirst()).members());
    var coOwners = new JsonArray(List.of(new JsonString("gone")));
    first.put("co_owners", coOwners);
    cells.set(0, new JsonObject(first));
    byte[] shared = CanonicalJson.write(new JsonArray(cells));

    var manifest = new TreeMap<>(((JsonObject) json(source.resolve(PlanPaths.MANIFEST))).members());
    var files = new TreeMap<>(((JsonObject) manifest.get("files")).members());
    files.put(chunk, new JsonString(Fingerprint.of(shared).text()));
    manifest.put("files", new JsonObject(files));
    manifest.put(
        "elements", new JsonArray(List.of(new JsonString("floor"), new JsonString("gone"))));
    manifest.put("model", new JsonString(ModelHash.read(site).orElseThrow()));
    manifest.remove("plan_id");
    var info = manifest.remove("info");
    String id = PlanReader.idOf(manifest);
    manifest.put("plan_id", new JsonString(id));
    manifest.put("info", info);
    Path target = site.resolve(PlanPaths.directory(id));
    DamagedPlans.copyTree(source, target);
    Files.write(target.resolve(chunk), shared);
    Files.write(target.resolve(PlanPaths.MANIFEST), CanonicalJson.write(new JsonObject(manifest)));
    return readPlan(id);
  }

  private TransactionRequest overlay(String dimension, Position at) throws IOException {
    var dirt = new Content.Plain("minecraft:dirt", Map.of());
    String id = "p-0000000000000001";
    StoredReceipt overlay =
        IndexSites.done(
            site,
            id,
            receipt ->
                new TransactionRequest(
                    id + ":" + receipt,
                    dimension,
                    1728600,
                    Map.of(),
                    List.of(List.of(new Cell(at, STONE, dirt)))));
    TransactionRequest request = new ReceiptStore(site).request(overlay);
    IndexSites.merge(site, overlay, IndexSites.claiming(id, request, "paint", "shapes:glaze"));
    return request;
  }

  private StoredReceipt releaseCoOwner(String dimension) throws IOException {
    String id = "p-16e763482cd5b72f";
    Path directory = Path.of(PlanPaths.directory(id));
    DamagedPlans.copyTree(
        FIXTURES.resolve("plan-directory/co-owner-only-release").resolve(directory),
        site.resolve(directory));
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                id, "sandbox", dimension, List.of(), List.of(new StoredReceipt.ConfirmChunk(0, 0))),
            new ReceiptStore.Review(Optional.empty()));
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    return IndexSites.merge(site, done, readPlan(id));
  }

  private PlanReading.Accepted readPlan(String id) throws IOException {
    return ((Reading.Accepted<PlanReading.Accepted>) PlanReader.read(site, id)).value();
  }

  private static JsonValue json(Path file) throws IOException {
    return ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
  }

  private static Snapshot planSnapshot(Path fixture, PlanReading.Accepted plan) throws IOException {
    String digest = plan.origin().snapshot().substring("sha256:".length());
    Snapshot source =
        ((Parsed.Accepted<Snapshot>)
                Snapshot.read(
                    Files.readAllBytes(fixture.resolve(StoredKind.SNAPSHOT.path(digest)))))
            .value();
    var chunk = new ChunkPos(0, 0);
    return new Snapshot(
        source.dimension(),
        source.tick(),
        source.minY(),
        source.height(),
        new Snapshot.Area(0, 0, 1, 1),
        source.chunks().stream().filter(each -> each.chunk().equals(chunk)).toList());
  }

  @Test
  void acceptingPartialDriftKeepsCellOrderAndPreservesUnreadAndMatchingRecords()
      throws IOException {
    DigestPrefix snapshot =
        store(readSnapshot("34901d16ee6dd056eeeaa47764ae875a81f9ee006afcc9a3f560ccc6bfa6cd90"));
    var earlier = new Position(4, 1, 0);
    var later = new Position(1, 1, 0);
    var matching = new Position(2, 1, 0);
    var unread = new Position(16, 1, 0);
    merged(List.of(new Cell(earlier, AIR, STONE), new Cell(unread, AIR, STONE)));
    merged(List.of(new Cell(later, AIR, STONE), new Cell(matching, STONE, AIR)));
    var drift = new DriftJudge(site);

    assertEquals(new DiffOutcome.Drifted(2, 3, List.of(FIRST, SECOND), 1), drift.diff(snapshot));
    assertEquals(
        new Outcome.Done<>(new DriftAccepted(2, Optional.of("a-000000000001"))),
        drift.accept(snapshot));

    IndexView view = IndexSites.view(site);
    assertEquals(
        List.of(
            new IndexAcceptance.Accepted(
                later, List.of(), "floor", STONE, AIR, "core:base", SECOND),
            new IndexAcceptance.Accepted(
                earlier, List.of(), "floor", STONE, AIR, "core:base", FIRST)),
        view.acceptances().getFirst().records());
    assertEquals(
        List.of(matching, unread),
        view.chunks().values().stream().flatMap(List::stream).map(IndexRecord::position).toList());
  }

  private void merged(List<Cell> cells) throws IOException {
    StoredReceipt receipt =
        IndexSites.done(
            site,
            PLAN,
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, "minecraft:overworld", 1728600, Map.of(), List.of(cells)));
    IndexSites.merge(
        site, receipt, IndexSites.plan(PLAN, new ReceiptStore(site).request(receipt), "floor"));
  }

  private static Snapshot readSnapshot(String digest) throws IOException {
    byte[] bytes = Files.readAllBytes(FIXTURES.resolve("check/snapshots/" + digest + ".json"));
    return switch (Snapshot.read(bytes)) {
      case Parsed.Accepted<Snapshot> accepted -> accepted.value();
      case Parsed.Invalid<Snapshot> invalid -> throw new AssertionError(invalid.refusal());
    };
  }

  private DigestPrefix store(Snapshot snapshot) throws IOException {
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Path stored = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(stored.getParent());
    Files.write(stored, bytes);
    return new DigestPrefix(digest);
  }
}
