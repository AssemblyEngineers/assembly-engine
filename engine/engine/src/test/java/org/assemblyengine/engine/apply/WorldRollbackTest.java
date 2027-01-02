package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldInspection;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.conversion.ConversionFixture;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexChange;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.index.IndexRecord;
import org.assemblyengine.engine.index.IndexView;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.RollbackComparison;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A world rollback must account for every later apply before any server lookup.
class WorldRollbackTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final String PLAN = "p-0123456789abcdef";
  private static final Position FIRST = new Position(4, 10, 7);
  private static final Position NEXT = new Position(4, 11, 7);
  @TempDir Path root;

  @BeforeEach
  void create() throws IOException {
    Files.createDirectories(root.resolve("part"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world sample { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("part/assembly.ae"),
        "assembly part { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"sample\"}");
  }

  /// Ownerless writes have no index records. Their exact requests and supports still matter.
  private StoredReceipt apply(
      WorldLayout layout, String dimension, Position at, List<Position> supports)
      throws IOException {
    var store = new ReceiptStore(layout);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, "sandbox", List.of(), List.of(), supports, Optional.empty());
    var cell =
        new Cell(
            at,
            new Content.Plain("minecraft:air", Map.of()),
            new Content.Plain("minecraft:stone", Map.of()));
    try (var lock = IndexFiles.lock(layout)) {
      var prepared =
          store.prepare(
              inputs,
              id ->
                  new TransactionRequest(
                      PLAN + ":" + id, dimension, 100, Map.of(), List.of(List.of(cell))));
      var result =
          new TransactionState(
              prepared.sentRequest().key(),
              new TransactionState.Request.Recorded(prepared.requestFingerprint()),
              1,
              1,
              new Progress.Done(prepared.number()));
      var done = store.complete(prepared, new StoredReceipt.Status.Done(result));
      var manifest = IndexManifest.empty().with(new TreeMap<>(), done.id());
      var change = new IndexChange(manifest, new TreeMap<>());
      return IndexFiles.commit(lock, root, store, List.of(done), change).getFirst();
    }
  }

  @Test
  void onlyImportedPlansRequireTheCheckedOriginalHeader(@TempDir Path original) throws IOException {
    String header =
        "site sample { language = 1 dimension = \"minecraft:overworld\""
            + " bounds = { min = [0,0,0] max = [15,15,15] } }";
    byte[] bytes = header.getBytes(StandardCharsets.UTF_8);
    Files.write(original.resolve("site.ae"), bytes);
    Files.createDirectory(original.resolve("data"));
    Files.writeString(original.resolve("data/value.bin"), "value");
    var data = List.of("data/value.bin");
    String model = ModelHash.read(original, data).orElseThrow();
    Path visible = Files.createDirectory(root.resolve("part/data")).resolve("value.bin");
    Files.writeString(visible, "value");

    // A complete one-file archive with the original header as its only payload.
    byte[] inventory =
        ("[{\"fingerprint\":\""
                + Fingerprint.of(bytes)
                + "\",\"kind\":\"file\",\"path\":\"site.ae\",\"size\":"
                + bytes.length
                + "}]")
            .getBytes(StandardCharsets.UTF_8);
    byte[] archive =
        ByteBuffer.allocate(16 + inventory.length + bytes.length)
            .put("AEUNDO02".getBytes(StandardCharsets.US_ASCII))
            .putLong(inventory.length)
            .put(inventory)
            .put(bytes)
            .array();
    Path store = root.resolve(".ae-world");
    Path pack = Files.write(store.resolve("undo.pack"), archive);
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + Fingerprint.of(archive)
            + "\",\"assembly\":\"part\",\"manifest\":null,\"plans\":{\""
            + PLAN
            + "\":\""
            + Fingerprint.of(bytes)
            + "\"},\"receipts\":0},\"world\":\"sample\"}");
    var layout = WorldLayout.open(root);
    assertFalse(Verifier.designsChanged(layout, PLAN, data, model));
    Files.writeString(visible, "changed");
    assertTrue(Verifier.designsChanged(layout, PLAN, data, model));
    Files.writeString(visible, "value");
    Files.delete(pack);
    assertTrue(Verifier.designsChanged(layout, PLAN, data, model));
    var current = List.of("part/data/value.bin");
    String currentModel = ModelHash.read(layout, current).orElseThrow();
    assertFalse(Verifier.designsChanged(layout, "p-0123456789abcdee", current, currentModel));
    assertTrue(Verifier.designsChanged(layout, PLAN, current, currentModel));
    Files.write(pack, new byte[1]);
    assertThrows(EngineIoException.class, () -> Verifier.designsChanged(layout, PLAN, data, model));
  }

  @Test
  void missingWorldReceiptAndSequenceGapNameTheDamagedEntry() throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    String entry = ReceiptStore.directory(layout) + "/" + first.id();
    Path file = root.resolve(entry + "/receipt.json");
    byte[] bytes = Files.readAllBytes(file);
    Files.delete(file);
    assertHistoryDamage(layout, Cause.WRONG_FILES, entry + "/receipt.json", "missing");
    Files.write(file, bytes);
    String later = ReceiptStore.directory(layout) + "/" + ApplyReplies.id(3);
    Files.createDirectory(root.resolve(later));
    Files.copy(file, root.resolve(later + "/receipt.json"));
    assertHistoryDamage(layout, Cause.MISNAMED, later, ApplyReplies.id(2));
  }

  @Test
  void aCopyUnderTheNextIdNamesTheWrongDirectory() throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    Path entries = root.resolve(ReceiptStore.directory(layout));
    String path = ReceiptStore.directory(layout) + "/" + ApplyReplies.id(2) + "/receipt.json";
    Path copy = root.resolve(path);
    Files.createDirectory(copy.getParent());
    Files.copy(entries.resolve(first.id()).resolve("receipt.json"), copy);
    assertHistoryDamage(layout, Cause.MISNAMED, path, first.id());
    Files.writeString(copy, Files.readString(copy).replace(first.id(), "r-1"));
    assertHistoryDamage(layout, Cause.INVALID_MEMBERS, path, "receipt_id");
  }

  @Test
  void journalsTakePriorityAndUnreadableFilesRemainIoFailures() throws IOException {
    var layout = WorldLayout.open(root);
    String entry = ReceiptStore.directory(layout) + "/" + ApplyReplies.id(1);
    Path directory = Files.createDirectories(root.resolve(entry));
    Path index =
        Files.createDirectories(layout.store().resolve("ownership")).resolve("pending.json");
    Files.createFile(index);
    assertEquals("index", PendingOperation.read(layout).orElseThrow().operation());
    Path publish = Files.createFile(layout.store().resolve(".publish-pending"));
    assertEquals("publish", PendingOperation.read(layout).orElseThrow().operation());
    Files.delete(publish);
    Files.delete(index);
    Path file = directory.resolve("receipt.json");
    Files.writeString(file, "{}");
    assertHistoryDamage(layout, Cause.INVALID_MEMBERS, entry + "/receipt.json", "receipt_id");
    Files.delete(file);
    Files.createDirectory(file);
    var engine = new Engine(layout);
    var prefix = new DigestPrefix("ab");
    assertThrows(EngineIoException.class, () -> engine.plan(prefix, prefix));
    assertThrows(
        EngineIoException.class,
        () -> engine.rollBack(ApplyReplies.id(1), "missing.json", "sandbox"));
  }

  private static void assertWriterRefusal(
      WorldLayout layout, Cause cause, String path, String detail) throws IOException {
    var engine = new Engine(layout);
    var prefix = new DigestPrefix("ab");
    var plan = (Outcome.Refused<?>) engine.plan(prefix, prefix);
    var rollback =
        (RollbackOutcome.Refused) engine.rollBack(ApplyReplies.id(1), "missing.json", "sandbox");
    assertEquals(plan.findings(), rollback.findings());
    var finding = plan.findings().getFirst();
    assertEquals(Code.APPLY_RECEIPTS, finding.code());
    assertEquals(cause, finding.cause());
    assertEquals(new Place.WholeFile(path), finding.place());
    assertTrue(finding.message().contains(path));
    assertTrue(finding.message().contains(detail));
  }

  private static void assertHistoryDamage(
      WorldLayout layout, Cause cause, String path, String detail) throws IOException {
    assertWriterRefusal(layout, cause, path, detail);
    var inspection = WorldInspection.inspect(layout.root()).members();
    assertEquals(new JsonString("invalid"), inspection.get("kind"));
    assertEquals(new JsonString(path), inspection.get("path"));
    assertTrue(((JsonString) inspection.get("reason")).value().contains(detail));
    assertEquals(JsonNull.NULL, inspection.get("settlement"));
  }

  private void assertMissingImportedHistory(WorldLayout layout, Path entry) throws IOException {
    String path = ReceiptStore.directory(layout) + "/" + ApplyReplies.id(1);
    Path entries = entry.getParent();
    Path saved = Files.move(entries, root.resolve("saved"));
    assertWriterRefusal(layout, Cause.WRONG_FILES, path, "missing");
    Files.move(saved, entries);
    Path moved = Files.move(entry, root.resolve("saved"));
    assertHistoryDamage(layout, Cause.WRONG_FILES, path, "missing");
    Files.move(moved, entry);
    Path receipt = entry.resolve("receipt.json");
    byte[] bytes = Files.readAllBytes(receipt);
    Files.delete(receipt);
    assertHistoryDamage(layout, Cause.WRONG_FILES, path + "/receipt.json", "missing");
    Files.write(receipt, bytes);
  }

  @Test
  void aSettledImportedApplyCanBeReversedWithNoPlanDirectory() throws IOException {
    Path original = Files.createDirectory(root.resolve("source"));
    var files = new ApplyFiles(original);
    var plans = new ApplyPlans(files);
    String id = plans.plan("minecraft:stone");
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      new ApplyServers(files)
          .agreeing(
              plans.registry,
              sandbox,
              live,
              ApplyReplies.state(id + ":" + ApplyReplies.id(1), 2, 202, 2, new Progress.Done(2)),
              ApplyReplies.state(id + ":" + ApplyReplies.id(2), 2, 202, 2, new Progress.Done(3)));
      var applied = ApplyRequests.apply(original, id, "sandbox", ApplyMode.APPLY);
      assertTrue(applied instanceof ApplyOutcome.Applied, applied.toString());
      Path sourceReceipt = original.resolve("receipts/" + ApplyReplies.id(1) + "/receipt.json");
      var originalReceipt =
          (JsonObject)
              ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(sourceReceipt))).value();
      var members = new TreeMap<>(originalReceipt.members());
      members.remove("supports");
      byte[] withoutSupport = CanonicalJson.write(new JsonObject(members));
      members.put(
          "supports",
          ((ReadResult.Accepted) CanonicalJson.read("[[4,10,7]]".getBytes(StandardCharsets.UTF_8)))
              .value());
      Files.write(sourceReceipt, CanonicalJson.write(new JsonObject(members)));
      var layout = imported(original);
      var importedStore = new ReceiptStore(layout);
      Path entry = layout.store().resolve("history/entries/" + ApplyReplies.id(1));
      Path review = Files.writeString(entry.resolve("review.json"), "{}");
      assertTrue(importedStore.read() instanceof Reading.Refused<?>);
      Files.delete(review);
      var receipt =
          layout.store().resolve("history/entries/" + ApplyReplies.id(1) + "/receipt.json");
      byte[] bytes = Files.readAllBytes(receipt);
      assertMissingImportedHistory(layout, entry);
      Files.write(receipt, withoutSupport);
      assertTrue(importedStore.read() instanceof Reading.Refused<?>);
      Files.write(receipt, bytes);
      var rollback = new Rollbacker(layout);
      var result = rollback.rollBack(ApplyReplies.id(1), "servers.json", "sandbox");
      assertTrue(result instanceof RollbackOutcome.RolledBack, result.toString());
      assertArrayEquals(bytes, Files.readAllBytes(receipt));
      assertFalse(Files.exists(layout.store().resolve("ownership/scope.json")));
      var history =
          ((Outcome.Done<List<StoredReceipt>>) new ReceiptStore(layout).checked()).value();
      assertTrue(history.getFirst().status() instanceof StoredReceipt.Status.RolledBack);
      var snapshot =
          ApplySnapshots.snapshotOf(
              new Snapshot.Area(0, 0, 1, 1),
              List.of(ApplySnapshots.layered(new ChunkPos(0, 0), ApplySnapshots.AIR)));
      var reversal = history.getLast();
      var query =
          new RestorationComparison.Query(
              id,
              "sandbox",
              Fingerprint.of(snapshot.toBytes()).digits(),
              List.of(
                  new RestorationComparison.Receipt(
                      reversal.id(),
                      history.getFirst().id(),
                      Optional.of(reversal.requestFingerprint()))));
      store(layout, "snapshots", snapshot.toBytes());
      var comparison = new RollbackComparison(layout).compare(query);
      assertTrue(comparison instanceof RestorationComparison.Compared, comparison.toString());
      assertArrayEquals(bytes, Files.readAllBytes(receipt));
      var view = ((Reading.Accepted<IndexView>) IndexReader.whole(layout, history)).value();
      assertEquals(0, view.recordCount());
      assertEquals(Map.of("part.floor", 1), view.manifest().elements());
      assertTrue(
          rollback.rollBack(ApplyReplies.id(1), "servers.json", "sandbox")
              instanceof RollbackOutcome.Declined);
      assertEquals(2, sandbox.posted().size());
    }
  }

  /// Retain the old request, receipt and ownership evidence, leaving a genuine gap in the plans.
  private WorldLayout imported(Path original) throws IOException {
    try (var paths = Files.walk(original.resolve(".ae/plans"))) {
      for (var file : paths.sorted(java.util.Comparator.reverseOrder()).toList())
        Files.delete(file);
    }
    Path world = root.resolve("converted");
    var layout = ConversionFixture.project(original, world, "part");
    String servers = Files.readString(original.resolve("servers.json"));
    Files.writeString(
        world.resolve("servers.json"), servers.replace(original.toString(), world.toString()));
    return layout;
  }

  @Test
  void appliesChecksAndRollsBackAWorldPlanThroughTheSharedHistory() throws IOException {
    var layout = WorldLayout.open(root);
    var engine = new Engine(layout);
    Files.writeString(
        root.resolve("part/design.ae"),
        "cells first { box = { min = [0,0,0] max = [1,0,0] } block = \"minecraft:stone\" }");
    var registry = PlanData.registry();
    var area = new Snapshot.Area(0, 0, 1, 1);
    var before =
        ApplySnapshots.snapshotOf(
            area, List.of(ApplySnapshots.layered(new ChunkPos(0, 0), ApplySnapshots.AIR)));
    var after =
        ApplySnapshots.snapshotOf(
            area, List.of(ApplySnapshots.layered(new ChunkPos(0, 0), ApplySnapshots.STONE)));
    var plan =
        ((Outcome.Done<Planned>)
                engine.plan(
                    store(layout, "snapshots", before.toBytes()),
                    store(layout, "registry", registry.toBytes())))
            .value();
    var snapshot = store(layout, "snapshots", after.toBytes());
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      new ApplyServers(new ApplyFiles(root))
          .agreeing(
              registry,
              sandbox,
              live,
              ApplyReplies.state(
                  plan.planId() + ":" + ApplyReplies.id(1), 2, 202, 2, new Progress.Done(2)),
              ApplyReplies.state(
                  plan.planId() + ":" + ApplyReplies.id(2), 2, 202, 2, new Progress.Done(3)));
      var applied =
          new Applier(layout)
              .apply(
                  new DigestPrefix(plan.planId().substring(2)),
                  "servers.json",
                  "sandbox",
                  ApplyMode.APPLY,
                  _ -> {});
      assertTrue(applied instanceof ApplyOutcome.Applied, applied.toString());
      var verification = new Verifier(layout).verify(ApplyReplies.id(1), snapshot);
      assertTrue(verification instanceof Verification.Landed, verification.toString());
      var receipts =
          ((Outcome.Done<List<StoredReceipt>>) new ReceiptStore(layout).checked()).value();
      var view = ((Reading.Accepted<IndexView>) IndexReader.whole(layout, receipts)).value();
      assertEquals(Map.of("part.first", 1), view.manifest().elements());
      assertEquals(2, view.recordCount());
      assertTrue(new IndexVerifier(layout).verify() instanceof Outcome.Done<?>);
      var rolled = new Rollbacker(layout).rollBack(ApplyReplies.id(1), "servers.json", "sandbox");
      assertTrue(rolled instanceof RollbackOutcome.RolledBack, rolled.toString());
      assertEquals(2, sandbox.posted().size());
      assertFalse(Files.exists(root.resolve(".ae")));
      assertFalse(Files.exists(root.resolve("index")));
      assertFalse(Files.exists(root.resolve("receipts")));
    }
  }

  private static DigestPrefix store(WorldLayout layout, String kind, byte[] bytes)
      throws IOException {
    String digest = Fingerprint.of(bytes).digits();
    Path directory = Files.createDirectories(layout.store().resolve(kind));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  @Test
  void namesEverySurvivingDependencyAndIgnoresTheSameCoordinatesInAnotherDimension()
      throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    var writer = apply(layout, DIMENSION, FIRST, List.of());
    var dependent = apply(layout, DIMENSION, NEXT, List.of(FIRST));
    apply(layout, "minecraft:the_nether", NEXT, List.of(FIRST));
    var decline =
        (RollbackOutcome.Declined)
            new Rollbacker(layout).rollBack(first.id(), "missing.json", "sandbox");
    assertEquals(RollbackOutcome.Reason.TOUCHED, decline.reason());
    assertEquals(
        List.of(
            new RollbackOutcome.Blocker(
                writer.id(), "part", DIMENSION, 4, 10, 7, RollbackOutcome.Reason.TOUCHED),
            new RollbackOutcome.Blocker(
                dependent.id(), "part", DIMENSION, 4, 10, 7, RollbackOutcome.Reason.DEPENDENT)),
        decline.blockers());
    assertEquals(Optional.of(dependent.id()), decline.undoFirst());
    assertEquals(
        4, ((Outcome.Done<List<StoredReceipt>>) new ReceiptStore(layout).checked()).value().size());
    assertFalse(Files.exists(root.resolve(".ae")));
  }

  @Test
  void laterStageNamesItsOwnersEvenOutsideTheTargetChunks() throws IOException {
    var layout = WorldLayout.open(root);
    var first = applyStage(layout, 0, List.of(new Position(0, 0, 0)));
    var later = applyStage(layout, 1, List.of(new Position(32, 0, 0)));
    var declined =
        (RollbackOutcome.Declined)
            new Rollbacker(layout).rollBack(first.id(), "missing.json", "sandbox");
    assertEquals(RollbackOutcome.Reason.LATER_STAGE, declined.reason());
    assertEquals(Optional.of(later.id()), declined.undoFirst());
    var blocker = declined.blockers().getFirst();
    assertEquals(32, blocker.x());
    assertEquals(List.of("part.main", "part.shared"), blocker.owners());
  }

  @Test
  void expandsTwoLargeLaterStagesOnceEach() throws IOException {
    var layout = WorldLayout.open(root);
    var first = applyStage(layout, 0, List.of(new Position(0, 0, 0)));
    for (int stage = 1; stage <= 2; stage++) {
      int x = stage * 32;
      var positions =
          java.util.stream.IntStream.range(0, 10_000)
              .mapToObj(i -> new Position(x + i % 16, i / 256, i / 16 % 16))
              .toList();
      applyStage(layout, stage, positions);
    }
    var declined =
        (RollbackOutcome.Declined)
            new Rollbacker(layout).rollBack(first.id(), "missing.json", "sandbox");
    assertEquals(20_000, declined.blockers().size());
    assertEquals(Optional.of(ApplyReplies.id(3)), declined.undoFirst());
  }

  /// Commit an actual stage and its shared owner records in a single chunk.
  private StoredReceipt applyStage(WorldLayout layout, int stage, List<Position> positions)
      throws IOException {
    var store = new ReceiptStore(layout);
    var inputs =
        new ReceiptStore.ApplyInputs(
            PLAN, "sandbox", List.of(), List.of(), List.of(), Optional.empty());
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var units = positions.stream().map(at -> List.of(new Cell(at, air, stone))).toList();
    try (var lock = IndexFiles.lock(layout)) {
      var prepared =
          store.prepareStage(
              inputs,
              stage,
              new ReceiptStore.Review(Optional.empty()),
              id -> new TransactionRequest(PLAN + ":" + id, DIMENSION, 100, Map.of(), units));
      var result =
          new TransactionState(
              prepared.sentRequest().key(),
              new TransactionState.Request.Recorded(prepared.requestFingerprint()),
              positions.size(),
              positions.size(),
              new Progress.Done(prepared.number()));
      var done = store.complete(prepared, new StoredReceipt.Status.Done(result));
      var previous = ((Reading.Accepted<List<StoredReceipt>>) store.read()).value();
      var before = ((Reading.Accepted<IndexView>) IndexReader.whole(layout, previous)).value();
      var manifest =
          new IndexManifest(
              new TreeMap<>(Map.of("part.main", 1, "part.shared", 2)),
              new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
              3,
              2,
              before.manifest().files(),
              done.id());
      var records =
          positions.stream()
              .map(at -> IndexRecord.live(at, 1, 1, done.number(), List.of(2)))
              .sorted(IndexRecord.ORDER)
              .toList();
      String path = Chunk.of(DIMENSION, positions.getFirst()).path();
      var change = IndexChange.of(manifest, new TreeMap<>(Map.of(path, records)));
      return IndexFiles.commit(lock, root, store, List.of(done), change).getFirst();
    }
  }

  @Test
  void namesThePrimaryAndEachCoOwnerOfALaterAdoption() throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    var second = apply(layout, DIMENSION, NEXT, List.of());
    var chunk = new Chunk(DIMENSION, 0, 0);
    var record = IndexRecord.live(FIRST, 1, 2, second.number(), List.of(1, 3));
    var manifest =
        new IndexManifest(
            new TreeMap<>(Map.of("part.first", 1, "part.main", 2, "part.last", 3)),
            new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false))),
            4,
            2,
            new TreeMap<>(),
            second.id());
    var index =
        new IndexView(
            true, manifest, new TreeMap<>(Map.of(chunk.path(), List.of(record))), List.of());
    var cells =
        new Rollbacker.Cells(DIMENSION, Set.of(FIRST), List.of(chunk), Set.of(), Set.of(), false);
    var evidence =
        WorldDependents.find(
            layout, new ReceiptStore(layout), List.of(first, second), first, cells, index);
    assertEquals(
        List.of("part.main", "part.first", "part.last"), evidence.blockers().getFirst().owners());
  }

  @Test
  void aRetainedUnitStillNeedsItsSupport() throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    var second = apply(layout, DIMENSION, NEXT, List.of(FIRST));
    var done = (StoredReceipt.Status.Done) second.status();
    var retained = second.withStatus(new StoredReceipt.Status.RolledBack(done.result()));
    var reversal =
        new StoredReceipt(
            ApplyReplies.id(3),
            new StoredReceipt.Kind.Rollback(
                second.id(),
                List.of(new RollbackOutcome.LeftCell(4, 11, 7, RollbackOutcome.LeftCause.UNIT))),
            PLAN,
            "sandbox",
            new StoredReceipt.Request.Unsent(DIMENSION),
            new StoredReceipt.Status.Done(Optional.empty()),
            second.indexAfter());
    var cells =
        new Rollbacker.Cells(DIMENSION, Set.of(FIRST), List.of(), Set.of(), Set.of(), false);
    var evidence =
        WorldDependents.find(
            layout,
            new ReceiptStore(layout),
            List.of(first, retained, reversal),
            first,
            cells,
            null);
    assertEquals(RollbackOutcome.Reason.DEPENDENT, evidence.reason());
    assertEquals(second.id(), evidence.blockers().getFirst().receiptId());
    assertTrue(evidence.blockers().getFirst().retained());
  }

  @Test
  void aBlockingStageRequiresTheLaterStageFirst() throws IOException {
    var layout = WorldLayout.open(root);
    var first = apply(layout, DIMENSION, FIRST, List.of());
    var second = apply(layout, DIMENSION, NEXT, List.of(FIRST));
    var third = apply(layout, DIMENSION, new Position(5, 11, 7), List.of());
    var cells =
        new Rollbacker.Cells(DIMENSION, Set.of(FIRST), List.of(), Set.of(), Set.of(), false);
    var evidence =
        WorldDependents.find(
            layout,
            new ReceiptStore(layout),
            List.of(first, stage(second, 1), stage(third, 2)),
            first,
            cells,
            null);
    assertEquals(
        List.of(second.id(), third.id()),
        evidence.blockers().stream().map(RollbackOutcome.Blocker::receiptId).toList());
    assertEquals(RollbackOutcome.Reason.LATER_STAGE, evidence.blockers().getLast().reason());
    assertEquals(5, evidence.blockers().getLast().x());
  }

  private static StoredReceipt stage(StoredReceipt receipt, int number) {
    return new StoredReceipt(
        receipt.id(),
        new StoredReceipt.Kind.Apply(List.of(), OptionalInt.of(number)),
        receipt.planId(),
        receipt.server(),
        receipt.request(),
        receipt.status(),
        receipt.indexAfter());
  }

  @Test
  void settlementRecoversPublicationWithoutStartingAnApply() throws IOException {
    var layout = WorldLayout.open(root);
    Path marker = Files.createFile(layout.store().resolve(".publish-pending"));
    Files.createDirectories(layout.store().resolve("plans/.publish"));
    Files.writeString(layout.store().resolve(".protections-previous"), "saved");
    Files.writeString(layout.store().resolve("protections.json"), "tentative");
    assertTrue(PendingOperation.read(layout).isPresent());
    assertTrue(
        new Rollbacker(layout).rollBack("r-000000000001", "missing.json", "sandbox")
            instanceof RollbackOutcome.Refused);
    assertTrue(
        new Applier(layout)
                .apply(
                    new DigestPrefix(PLAN.substring(2)),
                    "missing.json",
                    "sandbox",
                    ApplyMode.APPLY,
                    _ -> {})
            instanceof ApplyOutcome.Refused);
    assertTrue(Files.exists(marker));
    assertEquals(new Outcome.Done<>(List.of()), Reconciler.settle(layout, "missing.json"));
    assertEquals("saved", Files.readString(layout.store().resolve("protections.json")));
    assertFalse(Files.exists(marker));
    assertTrue(PendingOperation.read(layout).isEmpty());
    assertEquals(new Outcome.Done<>(List.of()), Reconciler.settle(layout, "missing.json"));
  }

  @Test
  void anImportedRollbackNoteNeedsItsOriginalFingerprintButNoPlan() throws IOException {
    var layout = WorldLayout.open(root);
    String digest = "sha256:" + "a".repeat(64);
    Path store = layout.store();
    Files.writeString(
        store.resolve("format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + digest
            + "\",\"assembly\":\"part\",\"manifest\":null,\"plans\":{\""
            + PLAN
            + "\":null},\"receipts\":0},\"world\":\"sample\"}");
    layout = WorldLayout.open(root);
    Path image = store.resolve("history/legacy/plans/" + PLAN + "/renders/iso.before.png");
    Files.createDirectories(image.getParent());
    Files.writeString(image, "checked image");
    String old = ".ae/plans/" + PLAN + "/renders/iso.before.png";
    String record =
        "{\"by\":\"reviewer\",\"plan_id\":\""
            + PLAN
            + "\",\"renders\":[{\"file\":\""
            + old
            + "\",\"hash\":\""
            + Fingerprint.of(Files.readAllBytes(image)).text()
            + "\"}],\"snapshot\":\""
            + digest
            + "\"}";
    String review = ".ae-world/reviews/" + PLAN + ".rollback.json";
    Files.createDirectories(root.resolve(review).getParent());
    Files.writeString(root.resolve(review), record);
    assertTrue(LiveGate.rollback(layout, PLAN) instanceof Outcome.Refused<?>);
    Files.writeString(
        store.resolve("conversion.json"),
        "{\"directories\":[],\"files\":{\""
            + review
            + "\":\""
            + Fingerprint.of(Files.readAllBytes(root.resolve(review))).text()
            + "\"},\"format\":2,\"world\":\"sample\"}");
    assertTrue(LiveGate.rollback(layout, PLAN) instanceof Outcome.Done<?>);
    Files.writeString(root.resolve(review), record.replace("reviewer", "second"));
    assertTrue(LiveGate.rollback(layout, PLAN) instanceof Outcome.Refused<?>);
    String current = root.relativize(image).toString().replace('\\', '/');
    Files.writeString(root.resolve(review), record.replace(old, current));
    assertTrue(LiveGate.rollback(layout, PLAN) instanceof Outcome.Done<?>);
    Files.writeString(image, "changed");
    assertTrue(LiveGate.rollback(layout, PLAN) instanceof Outcome.Refused<?>);
  }
}
