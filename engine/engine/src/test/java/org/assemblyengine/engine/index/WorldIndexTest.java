package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.Reconciler;
import org.assemblyengine.engine.conversion.ConversionFixture;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.ForcedFileSystem;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// A world keeps owner IDs across the first commit after conversion.
class WorldIndexTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final Chunk CHUNK = new Chunk(DIMENSION, 0, 0);
  private static final String ID = "r-000000000001";
  private static final String SCOPE = ".ae-world/ownership/scope.json";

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

  private static StoredReceipt done(ReceiptStore store) throws IOException {
    var inputs =
        new ReceiptStore.IndexOnlyInputs(
            "p-0123456789abcdef",
            "sandbox",
            DIMENSION,
            List.of(new StoredReceipt.ConfirmChunk(0, 0)),
            List.of());
    var prepared = store.prepareIndexOnly(inputs, new ReceiptStore.Review(Optional.empty()));
    return store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
  }

  private static IndexChange change(String prefix, String receipt) {
    var elements = new TreeMap<>(Map.of(prefix + "first", 1, prefix + "second", 2));
    var roles = new TreeMap<>(Map.of("core:base", new IndexManifest.Role("body", 1, false)));
    var manifest = new IndexManifest(elements, roles, 3, 2, new TreeMap<>(), receipt);
    var record = IndexRecord.live(new Position(0, 0, 0), 1, 1, 1, List.of(2));
    return IndexChange.of(manifest, new TreeMap<>(Map.of(CHUNK.path(), List.of(record))));
  }

  private static IndexView accepted(Reading<IndexView> reading) {
    return switch (reading) {
      case Reading.Accepted<IndexView>(var view) -> view;
      case Reading.Refused<IndexView>(var refusal) -> throw new AssertionError(refusal);
    };
  }

  @Test
  void aPowerCutAfterTheJournalReplaysOnceUnderTheWorldLock() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    var applied = done(store);
    var change = change("part.", applied.id());
    var disk = new ForcedFileSystem(root);
    disk.cutBefore(layout.store().resolve("ownership/minecraft/overworld")::equals);
    try (var lock = IndexFiles.lock(layout, disk)) {
      assertThrows(
          ForcedFileSystem.PowerCut.class,
          () -> IndexFiles.commit(lock, root, store, List.of(applied), change));
    }
    Path recovered = disk.recoverInto(root.resolve("restart"));
    var reopened = WorldLayout.open(recovered);
    assertTrue(Files.exists(recovered.resolve(IndexReader.pending(reopened))));
    var result = (Outcome.Done<List<StoredReceipt>>) Reconciler.settle(reopened, "missing.json");
    assertEquals(result, Reconciler.settle(reopened, "missing.json"));
    assertFalse(Files.exists(recovered.resolve(IndexReader.pending(reopened))));
    assertEquals(
        change.manifest(), accepted(IndexReader.whole(reopened, result.value())).manifest());
    assertEquals(
        Optional.of(Fingerprint.of(change.manifest().bytes(reopened)).text()),
        result.value().getFirst().indexAfter());
    assertFalse(Files.exists(recovered.resolve(".ae")));
  }

  @Test
  void ordinaryReadsKeepTheOriginalManifestWithoutAHeadInventory() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var lock = IndexFiles.lock(layout)) {
      var first = done(store);
      var initial = change("part.", first.id());
      var committed = IndexFiles.commit(lock, root, store, List.of(first), initial);
      var manifest = accepted(IndexReader.whole(layout, committed)).manifest();
      assertTrue(manifest.heads().isEmpty());
      assertArrayEquals(initial.manifest().bytes(layout), manifest.bytes(layout));
      assertEquals(
          manifest, accepted(IndexReader.part(layout, committed, List.of(CHUNK))).manifest());
      assertThrows(IllegalArgumentException.class, () -> IndexReader.inventory(layout));
    }
  }

  @Test
  void refusesAnOlderManifestEvenWhenItsOwnReceiptStillVouchesForIt() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var lock = IndexFiles.lock(layout)) {
      var first = done(store);
      var initial = change("part.", first.id());
      var committed = IndexFiles.commit(lock, root, store, List.of(first), initial);
      Path manifest = layout.store().resolve("ownership/manifest.json");
      byte[] old = Files.readAllBytes(manifest);
      var next = done(store);
      var adoption =
          new IndexChange(
              initial.manifest().with(initial.manifest().files(), next.id()), new TreeMap<>());
      var updated =
          IndexFiles.commit(lock, root, store, List.of(committed.getFirst(), next), adoption);
      Files.write(manifest, old);
      assertTrue(IndexReader.whole(layout, updated) instanceof Reading.Refused<?>);
      assertTrue(IndexReader.part(layout, updated, List.of(CHUNK)) instanceof Reading.Refused<?>);
    }
  }

  @Test
  void interruptionBeforeRenameLeavesNoScratchInOwnership() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    var applied = done(store);
    var change = change("part.", applied.id());
    Path pending = root.resolve(IndexReader.pending(layout));
    try (var lock =
        IndexFiles.lock(
            layout,
            (path, channel) -> {
              channel.force(true);
              if (Files.exists(pending) && path.getFileName().toString().endsWith(".tmp")) {
                throw new IllegalStateException("interruption before rename");
              }
            })) {
      assertThrows(
          IllegalStateException.class,
          () -> IndexFiles.commit(lock, root, store, List.of(applied), change));
    }
    assertTrue(Files.exists(pending));
    var settled = (Outcome.Done<List<StoredReceipt>>) Reconciler.settle(layout, "missing.json");
    assertEquals(settled, Reconciler.settle(layout, "missing.json"));
    assertEquals(
        change.manifest(), accepted(IndexReader.whole(layout, settled.value())).manifest());
  }

  @Test
  void worldCommitAndProjectionUseOneOwnerTable() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new ReceiptStore(layout);
    try (var lock = IndexFiles.lock(layout)) {
      var applied = done(store);
      var change = change("part.", applied.id());
      var receipts = IndexFiles.commit(lock, root, store, List.of(applied), change);
      assertArrayEquals(
          change.manifest().bytes(layout),
          Files.readAllBytes(layout.store().resolve("ownership/manifest.json")));
      assertEquals(
          Optional.of(Fingerprint.of(change.manifest().bytes(layout)).text()),
          receipts.getFirst().indexAfter());
      assertEquals(change.manifest(), accepted(IndexReader.whole(layout, receipts)).manifest());
      var scope = new IndexReader.PlanScope(List.of(), DIMENSION, Set.of("part.first"));
      var view = accepted(IndexReader.forPlan(layout, receipts, scope));
      assertEquals(List.of(2), view.records(CHUNK).getFirst().coOwners());
      assertFalse(Files.exists(root.resolve("index")));
      assertFalse(Files.exists(root.resolve(".ae")));
    }
  }

  @Test
  void theFirstCommitRetiresTheLegacyScopeWithItsManifest() throws IOException {
    var old = new ReceiptStore(root);
    var applied = done(old);
    var change = change("", ID);
    List<StoredReceipt> receipts;
    try (var lock = IndexFiles.lock(root)) {
      receipts = IndexFiles.commit(lock, root, old, List.of(applied), change);
    }
    String print = receipts.getFirst().indexAfter().orElseThrow();
    Files.createDirectories(root.resolve(".ae-world/history"));
    Files.move(root.resolve("receipts"), root.resolve(".ae-world/history/entries"));
    Files.move(root.resolve("index"), root.resolve(".ae-world/ownership"));
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + print
            + "\",\"assembly\":\"part\",\"manifest\":\""
            + print
            + "\",\"plans\":{},\"receipts\":1},\"world\":\"sample\"}");
    var layout = WorldLayout.open(root);
    assertTrue(IndexReader.whole(layout, receipts) instanceof Reading.Refused<?>);
    String scope =
        "{\"elements\":{\"part.first\":1,\"part.second\":2},\"manifest\":\"" + print + "\"}";
    Files.writeString(root.resolve(SCOPE), scope.replace("first", "wrong"));
    assertTrue(IndexReader.whole(layout, receipts) instanceof Reading.Refused<?>);
    Files.writeString(root.resolve(SCOPE), scope);
    ConversionFixture.recordWithoutArchive(layout);
    var before = accepted(IndexReader.whole(layout, receipts));
    assertEquals(Map.of("part.first", 1, "part.second", 2), before.manifest().elements());
    var store = new ReceiptStore(layout);
    try (var lock = IndexFiles.lock(layout)) {
      var next = done(store);
      var update =
          new IndexChange(
              before.manifest().with(before.manifest().files(), next.id()), new TreeMap<>());
      var updated =
          IndexFiles.commit(lock, root, store, List.of(receipts.getFirst(), next), update);
      assertFalse(Files.exists(root.resolve(SCOPE)));
      assertEquals(update.manifest(), accepted(IndexReader.whole(layout, updated)).manifest());
      assertEquals(Optional.of(print), updated.getFirst().indexAfter());
    }
  }
}
