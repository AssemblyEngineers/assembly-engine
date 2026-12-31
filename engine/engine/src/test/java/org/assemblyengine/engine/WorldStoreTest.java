package org.assemblyengine.engine;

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
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.PruneRequest;
import org.assemblyengine.engine.command.Pruned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.TestManifests;
import org.assemblyengine.engine.store.prune.SnapshotPruner;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises selection and pending-operation inspection with stray legacy files present.
class WorldStoreTest {
  private static final String DIMENSION = "minecraft:overworld";
  private static final String ENTRY = ".ae-world/history/entries/r-000000000001/receipt.json";

  @TempDir Path root;

  @BeforeEach
  void create() throws IOException {
    write("world.ae", "world sample { format = 2 language = 1 }");
    write(
        "part/assembly.ae",
        "assembly part { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    write(".ae-world/format.json", "{\"features\":[],\"format\":2,\"world\":\"sample\"}");
  }

  private Path write(String path, String text) throws IOException {
    Path file = root.resolve(path);
    Files.createDirectories(file.getParent());
    return Files.writeString(file, text);
  }

  private static Snapshot tile(String dimension) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(new Content.Plain("minecraft:air", Map.of())),
            List.of(new SnapshotChunk.Run(0, 4096)));
    return new Snapshot(dimension, 1, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }

  @Test
  void aCompetingWorldLockRefusesBeforePruning() throws IOException {
    var layout = WorldLayout.open(root);
    try (var _ = IndexFiles.lock(layout)) {
      var failure =
          assertThrows(
              EngineIoException.class,
              () -> new SnapshotPruner(layout).prune(new PruneRequest(List.of(), false, false)));
      assertEquals(".ae-world/ownership/lock", failure.path());
      assertFalse(Files.exists(layout.store().resolve("snapshots")));
    }
  }

  @Test
  void pruningRetainsTheCaptureUsedByDriftAcceptance() throws IOException {
    var layout = WorldLayout.open(root);
    String retained = "a".repeat(64);
    String unused = "b".repeat(64);
    Path kept = write(".ae-world/snapshots/" + retained + ".json", "{}");
    Path dropped = write(".ae-world/snapshots/" + unused + ".json", "{}");
    Path stray = write(".ae/snapshots/" + unused + ".json", "{}");
    Path acceptance =
        write(
            ".ae-world/ownership/accepted/a-000000000001.json",
            "{\"snapshot\":\"sha256:" + retained + "\"}");
    var pruner = new SnapshotPruner(layout);
    var request = new PruneRequest(List.of(), false, false);
    Files.writeString(acceptance, "{}");
    assertTrue(pruner.prune(request) instanceof Outcome.Refused<?>);
    assertTrue(Files.exists(dropped));
    Files.writeString(acceptance, "{\"snapshot\":\"sha256:" + retained + "\"}");
    var result = (Outcome.Done<Pruned>) pruner.prune(request);
    assertEquals(List.of(new Pruned.File(Pruned.Kind.SNAPSHOT, unused)), result.value().files());
    assertTrue(Files.exists(kept));
    assertTrue(Files.exists(stray));
    assertFalse(Files.exists(dropped));
    assertTrue(Files.exists(layout.store().resolve("ownership/lock")));
    assertFalse(Files.exists(root.resolve(".ae/index/lock")));
  }

  @Test
  void aReviewAloneRetainsTheCaptureAndItsTiles() throws IOException {
    var layout = WorldLayout.open(root);
    String manifest = TestManifests.store(root, List.of(tile(DIMENSION)));
    Path source = root.resolve(".ae/snapshots");
    Path snapshots = layout.store().resolve("snapshots");
    Files.move(source, snapshots);
    Files.move(root.resolve(".ae/manifests"), layout.store().resolve("manifests"));
    byte[] bytes = tile(DIMENSION).toBytes();
    Path kept = snapshots.resolve(StoreReader.digest(bytes) + ".json");
    Path unused = write(".ae-world/snapshots/" + "c".repeat(64) + ".json", "{}");
    Path review =
        write(
            ENTRY.replace("receipt.json", "review.json"),
            "{\"snapshot\":\"sha256:" + manifest + "\"}");
    var prune = new SnapshotPruner(layout);
    var request = new PruneRequest(List.of(), false, false);
    assertTrue(prune.prune(request) instanceof Outcome.Done<?>);
    assertTrue(Files.exists(kept));
    assertFalse(Files.exists(unused));
    Files.move(
        review,
        Files.createDirectories(layout.store().resolve("reviews"))
            .resolve("p-0123456789abcdef.rollback.json"));
    assertTrue(prune.prune(request) instanceof Outcome.Done<?>);
    assertTrue(Files.exists(kept));
    Files.writeString(review, "{}");
    assertTrue(prune.prune(request) instanceof Outcome.Refused<?>);
    assertTrue(Files.exists(kept));
  }

  @Test
  void worldSelectorsAndCapturesUseOnlyTheWorldNamespace() throws IOException {
    var layout = WorldLayout.open(root);
    var store = new SnapshotStore(layout, new SnapshotCache());
    String manifest = TestManifests.store(root, List.of(tile(DIMENSION)));
    var prefix = new DigestPrefix(manifest);
    assertEquals(List.of(), store.snapshotCandidates(prefix));
    assertEquals(
        Cause.UNKNOWN,
        ((Outcome.Refused<SnapshotLoad>) store.loadSnapshot(prefix)).findings().getFirst().cause());
    String path = ".ae-world/manifests/" + manifest + ".json";
    Files.createDirectories(layout.store().resolve("manifests"));
    Files.copy(root.resolve(".ae/manifests/" + manifest + ".json"), root.resolve(path));
    assertEquals(
        Cause.MISSING_TILE,
        ((Outcome.Refused<SnapshotLoad>) store.loadSnapshot(prefix)).findings().getFirst().cause());
    byte[] bytes = tile(DIMENSION).toBytes();
    String snapshot = ".ae-world/snapshots/" + StoreReader.digest(bytes) + ".json";
    Files.createDirectories(layout.store().resolve("snapshots"));
    Files.write(root.resolve(snapshot), bytes);
    SnapshotLoad load = ((Outcome.Done<SnapshotLoad>) store.loadSnapshot(prefix)).value();
    assertEquals(path, load.path());
    assertEquals(List.of(path, snapshot), List.copyOf(load.capturedFiles().keySet()));
    assertArrayEquals(
        bytes,
        SnapshotLoad.restore(path, load.capturedFiles())
            .orElseThrow()
            .capturedFiles()
            .get(snapshot));
    assertTrue(
        SnapshotLoad.restore(
                path, Map.of(path, load.bytes(), snapshot.replace(".ae-world", ".ae"), bytes))
            .isEmpty());
    assertEquals(
        snapshot,
        ((Outcome.Done<SnapshotLoad>)
                store.loadSnapshot(new DigestPrefix(StoreReader.digest(bytes))))
            .value()
            .path());
  }

  @Test
  void refusesAnotherDimensionEvenWithAValidDigest() throws IOException {
    var layout = WorldLayout.open(root);
    byte[] bytes = tile("minecraft:the_end").toBytes();
    String digest = StoreReader.digest(bytes);
    Files.createDirectories(layout.store().resolve("snapshots"));
    Files.write(layout.store().resolve("snapshots/" + digest + ".json"), bytes);
    var store = new SnapshotStore(layout);
    var refused = (Outcome.Refused<SnapshotLoad>) store.loadSnapshot(new DigestPrefix(digest));
    assertEquals(Cause.OTHER_DIMENSION, refused.findings().getFirst().cause());
    write(".ae/registry/" + digest + ".json", "{}");
    assertTrue(
        store.open(StoredKind.REGISTRY, new DigestPrefix(digest)) instanceof Outcome.Refused<?>);
  }

  @Test
  void inspectionReportsUnsettledWorkWithoutRecoveringOrLocking() throws IOException {
    var layout = WorldLayout.open(root);
    write(".ae/index/pending.json", "{}");
    assertTrue(PendingOperation.read(layout).isEmpty());
    String receipt =
        "{\"assembly\":\"part\",\"format\":2,\"kind\":\"apply\",\"receipt_id\":\"r-000000000001\",\"state\":\"prepared\",\"world\":\"sample\"}";
    write(ENTRY, receipt);
    assertEquals(new PendingOperation("apply", ENTRY), PendingOperation.read(layout).orElseThrow());
    write(ENTRY, receipt.replace("apply", "rollback").replace("prepared", "done"));
    assertEquals(
        new PendingOperation("rollback", ENTRY), PendingOperation.read(layout).orElseThrow());
    Path index = write(".ae-world/ownership/pending.json", "{}");
    assertEquals(
        new PendingOperation("index", ".ae-world/ownership/pending.json"),
        PendingOperation.read(layout).orElseThrow());
    Path publish = write(".ae-world/.publish-pending", "");
    assertEquals(
        new PendingOperation("publish", ".ae-world/.publish-pending"),
        PendingOperation.read(layout).orElseThrow());
    assertTrue(Files.exists(index));
    assertTrue(Files.exists(publish));
    assertFalse(Files.exists(layout.store().resolve("ownership/lock")));
    Files.delete(publish);
    Files.delete(index);
    write(ENTRY, receipt.replace("prepared", "failed"));
    assertTrue(PendingOperation.read(layout).isEmpty());
    write(ENTRY, receipt.replace("sample", "other"));
    assertThrows(IOException.class, () -> PendingOperation.read(layout));
  }
}
