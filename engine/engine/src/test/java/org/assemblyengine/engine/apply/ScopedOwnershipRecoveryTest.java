package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexSites;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.schema.PositionJson;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Restores done receipts over the same accepted index that refuses the incoming scoped apply.
class ScopedOwnershipRecoveryTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String PLAN = "p-9dc975ac34802936";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String CELL_FILE = "cells/c.0.0.json";
  private static final Position OCCUPIED = new Position(3, 0, 1);
  private static final Position FREE = new Position(8, 0, 1);
  private static final Chunk NEAR = Chunk.of(DIMENSION, OCCUPIED);

  @TempDir Path site;

  @BeforeEach
  void restoreSite() throws IOException {
    DamagedPlans.copyTree(FIXTURES.resolve("apply/refused-claimed/site"), site);
    DamagedPlans.copyTree(
        FIXTURES.resolve("receipt/doorway-twice-claimed/receipts"), site.resolve("receipts"));
    DamagedPlans.copyTree(FIXTURES.resolve("index/merged-claim/index"), site.resolve("index"));
  }

  @Test
  void refusesAnUnstagedWriteOverAnotherLiveScopedRole() throws IOException {
    var files = new ApplyFiles(site);
    StoredReceipt restored =
        IndexSites.done(site, PLAN, new ApplyReceipts(files).planRequest(PLAN, PLAN));

    assertRecoveryRefused(restored);
  }

  @Test
  void refusesTheSameWriteInTheFirstStage() throws IOException {
    PlanReading.Accepted plan = stagedPlan(List.of(OCCUPIED, FREE), false);

    assertRecoveryRefused(doneStage(plan.stage(0), List.of()));
  }

  @Test
  void recoversAFreeFirstStageAndRefusesTheCollisionInTheNextStage() throws IOException {
    PlanReading.Accepted plan = stagedPlan(List.of(FREE, OCCUPIED), false);
    StoredReceipt first = doneStage(plan.stage(0), List.of());

    assertRecovered(first);
    assertRecoveryRefused(doneStage(plan.stage(1), List.of()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void recoversAScopedWriteWithTheReleaseInTheSameOrEarlierStage(boolean writeFirst)
      throws IOException {
    var order = writeFirst ? List.of(OCCUPIED, FREE) : List.of(FREE, OCCUPIED);
    PlanReading.Accepted plan = stagedPlan(order, true);
    StoredReceipt first = doneStage(plan.stage(0), List.of(new StoredReceipt.ConfirmChunk(0, 0)));

    assertRecovered(first);
    assertRecovered(doneStage(plan.stage(1), List.of()));
  }

  @Test
  void aLaterStageCannotUseAnEarlierReleaseToExcuseARevivedScopedRecord() throws IOException {
    PlanReading.Accepted plan = stagedPlan(List.of(FREE, OCCUPIED), true);
    StoredReceipt replacement = replaceOccupiedCell();
    assertRecovered(doneStage(plan.stage(0), List.of(new StoredReceipt.ConfirmChunk(0, 0))));

    // The first stage released paint's other record. Undoing the replacement on this cell
    // revives its older record after the stage that could release it has already merged.
    var store = new ReceiptStore(site);
    StoredReceipt rollback = store.prepareRollback(replacement, "sandbox", 1728600, Map.of());
    assertRecovered(complete(store, rollback));

    IndexView read = IndexSites.view(site);
    assertFalse(Applier.touchesClaimed(read, plan, OptionalInt.of(0)));
    assertTrue(Applier.touchesClaimed(read, plan, OptionalInt.of(1)));
    assertRecoveryRefused(doneStage(plan.stage(1), List.of()));
  }

  private StoredReceipt replaceOccupiedCell() throws IOException {
    Path source = site.resolve(PlanPaths.directory(PLAN));
    var cells = (JsonArray) readJson(source.resolve(CELL_FILE));
    var write = new TreeMap<>(((JsonObject) cells.elements().getFirst()).members());
    write.put(
        "owner",
        new JsonObject(
            Map.of("element", new JsonString("shine"), "role", new JsonString("core:base"))));
    var manifest =
        new TreeMap<>(((JsonObject) readJson(source.resolve(PlanPaths.MANIFEST))).members());
    manifest.put(
        "elements",
        new JsonArray(
            List.of(new JsonString("doorway"), new JsonString("paint"), new JsonString("shine"))));
    manifest.put(
        "roles",
        new JsonObject(
            Map.of(
                "core:base",
                new JsonObject(
                    Map.of("class", new JsonString("body"), "scoped", JsonBoolean.FALSE)))));
    String plan =
        publish(
            source,
            manifest,
            Map.of(CELL_FILE, CanonicalJson.write(new JsonArray(List.of(new JsonObject(write))))));
    var requests = new ApplyReceipts(new ApplyFiles(site));
    StoredReceipt receipt = IndexSites.done(site, plan, requests.planRequest(plan, plan));
    assertRecovered(receipt);
    var held = (Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read();
    return held.value().getLast();
  }

  private void assertRecoveryRefused(StoredReceipt receipt) throws IOException {
    var files = new ApplyFiles(site);
    Map<String, String> before = files.files();
    String lastIndexed = IndexSites.view(site).manifest().receipt();
    Path manifest = site.resolve("index/manifest.json");
    Path chunk = site.resolve("index").resolve(NEAR.path());
    byte[] manifestBefore = Files.readAllBytes(manifest);
    byte[] chunkBefore = Files.readAllBytes(chunk);

    String named = receipt.id();
    var finding =
        new Finding.Named(
            Code.APPLY_RECONCILE,
            Cause.WRONG_PLAN,
            new Place.WholeFile("receipts/" + named),
            named);
    assertEquals(new RollbackOutcome.Refused(List.of(finding)), recover());

    assertArrayEquals(manifestBefore, Files.readAllBytes(manifest));
    assertArrayEquals(chunkBefore, Files.readAllBytes(chunk));
    var after = new TreeMap<>(files.files());
    if (!before.containsKey(".ae/index/lock")) {
      after.remove(".ae/index/lock");
    }
    assertEquals(before, after);
    assertEquals(lastIndexed, IndexSites.view(site).manifest().receipt());
    var held = (Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read();
    assertTrue(held.value().getLast().indexAfter().isEmpty());
  }

  private void assertRecovered(StoredReceipt receipt) throws IOException {
    assertEquals(
        new RollbackOutcome.Declined(id(99), RollbackOutcome.Reason.UNKNOWN_RECEIPT), recover());
    IndexView index = IndexSites.view(site);
    assertEquals(receipt.id(), index.manifest().receipt());
  }

  /// Rollback reaches reconciliation before deciding that the receipt is unknown or reaching a
  /// server. A done restored receipt requires no lookup.
  private RollbackOutcome recover() throws IOException {
    return new Rollbacker(site).rollBack(id(99), "servers.json", "sandbox");
  }

  private StoredReceipt doneStage(
      PlanReading.Request request, List<StoredReceipt.ConfirmChunk> releaseChunks)
      throws IOException {
    var store = new ReceiptStore(site);
    var prepared =
        store.prepareStage(
            new ReceiptStore.ApplyInputs(
                request.planId(), "sandbox", List.of(), releaseChunks, List.of(), Optional.empty()),
            request.stageNumber().orElseThrow(),
            new ReceiptStore.Review(Optional.empty()),
            id ->
                new TransactionRequest(
                    request.planId() + ":" + id,
                    DIMENSION,
                    1728600,
                    Map.of(),
                    request.cells().units()));
    return complete(store, prepared);
  }

  private static StoredReceipt complete(ReceiptStore store, StoredReceipt prepared)
      throws IOException {
    long cells = prepared.request().cellCount();
    var result =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(prepared.requestFingerprint()),
            cells,
            cells,
            new Progress.Done(2));
    return store.complete(prepared, new StoredReceipt.Status.Done(result));
  }

  /// Adds a second write to the fixture and publishes a two-stage plan. Unit order selects which
  /// stage reaches the occupied cell, independently of chunk-file order.
  private PlanReading.Accepted stagedPlan(List<Position> order, boolean release)
      throws IOException {
    Path source = site.resolve(PlanPaths.directory(PLAN));
    var cells = (JsonArray) readJson(source.resolve(CELL_FILE));
    var free = new TreeMap<>(((JsonObject) cells.elements().getFirst()).members());
    free.put("at", PositionJson.write(FREE));
    var units =
        new JsonArray(
            order.stream()
                .<JsonValue>map(at -> new JsonArray(List.of(PositionJson.write(at))))
                .toList());
    Map<String, byte[]> changed =
        Map.of(
            CELL_FILE,
            CanonicalJson.write(
                new JsonArray(List.of(cells.elements().getFirst(), new JsonObject(free)))),
            PlanPaths.ORDER,
            CanonicalJson.write(new JsonObject(Map.of("units", units))),
            Staging.FILE,
            new Staging(1, List.of(1, 1)).bytes());

    var manifest =
        new TreeMap<>(((JsonObject) readJson(source.resolve(PlanPaths.MANIFEST))).members());
    if (release) {
      manifest.put("releases", new JsonArray(List.of(new JsonString("paint"))));
      manifest.put("released_through", new JsonInteger(2));
    }
    String plan = publish(source, manifest, changed);
    return new ApplyFiles(site).readPlan(plan);
  }

  private String publish(Path source, Map<String, JsonValue> manifest, Map<String, byte[]> changed)
      throws IOException {
    var prints = new TreeMap<>(((JsonObject) manifest.get("files")).members());
    changed.forEach(
        (file, bytes) -> prints.put(file, new JsonString(Fingerprint.of(bytes).text())));
    manifest.put("files", new JsonObject(prints));
    manifest.remove("plan_id");
    JsonValue info = manifest.remove("info");
    String plan = PlanReader.idOf(manifest);
    manifest.put("plan_id", new JsonString(plan));
    manifest.put("info", info);
    Path target = site.resolve(PlanPaths.directory(plan));
    DamagedPlans.copyTree(source, target);
    for (var file : changed.entrySet()) {
      Files.write(target.resolve(file.getKey()), file.getValue());
    }
    Files.write(target.resolve(PlanPaths.MANIFEST), CanonicalJson.write(new JsonObject(manifest)));
    return plan;
  }

  private static JsonValue readJson(Path path) throws IOException {
    return ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(path))).value();
  }
}
