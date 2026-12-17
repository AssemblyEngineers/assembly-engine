package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.render.scene.ColumnProbe;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises probe replies through the site's stored inputs.
class ColumnProbeStoreTest {
  private static final String REGISTRY =
      "59af5a56a97b03605c57066674029785c5697c64a344929004337b9b3ea30900";
  private static final String REGISTRY_PATH = StoredKind.REGISTRY.path(REGISTRY);
  private static final String ABSENT = "0".repeat(64);
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  @TempDir Path site;

  private String manifest;

  @BeforeEach
  void storeEvidence() throws Exception {
    manifest = TestManifests.store(site, List.of(airTile(0), airTile(1)));
    Path registry = site.resolve(REGISTRY_PATH);
    Files.createDirectories(registry.getParent());
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"));
    Files.copy(fixtures.resolve("snapshot-store/registry-sturdy").resolve(REGISTRY_PATH), registry);
  }

  @Test
  void aBackupCannotShadowTheExactRegistry() throws Exception {
    var store = new SnapshotStore(site);
    JsonValue request = params(manifest, REGISTRY);
    SceneReply expected = ColumnProbe.answer(store, request);
    assertInstanceOf(SceneReply.Result.class, expected);

    Files.copy(
        site.resolve(REGISTRY_PATH),
        site.resolve(StoredKind.REGISTRY.directory()).resolve(REGISTRY + "-backup.json"));

    assertEquals(expected, ColumnProbe.answer(store, request));
    assertEquals(
        new Outcome.Refused<>(
            List.of(new Finding.Named(Code.STORED_FILE, Cause.AMBIGUOUS, Place.NONE, REGISTRY))),
        store.open(StoredKind.REGISTRY, new DigestPrefix(REGISTRY)));

    Files.writeString(site.resolve(REGISTRY_PATH), "{}");
    assertFinding(
        ColumnProbe.answer(store, request),
        new Finding.Named(
            Code.STORED_FILE, Cause.MISNAMED, new Place.WholeFile(REGISTRY_PATH), REGISTRY));
  }

  @Test
  void aSnapshotRemovedAtOpenIsUnknown() throws Exception {
    String digest = tileDigest(0);
    assertSelectedSnapshotDisappears(digest, StoredKind.SNAPSHOT.path(digest));
  }

  @Test
  void aManifestRemovedAtOpenIsUnknown() throws Exception {
    assertSelectedSnapshotDisappears(manifest, manifestPath());
  }

  /// The requested snapshot wins over an unavailable registry and a new probe can still run.
  private void assertSelectedSnapshotDisappears(String digest, String path) throws Exception {
    var store = deleteOnOpen(path);
    assertFinding(
        ColumnProbe.answer(store, params(digest, ABSENT)),
        new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, digest));
    assertInstanceOf(
        SceneReply.Result.class, ColumnProbe.answer(store, params(tileDigest(1), REGISTRY)));
  }

  @Test
  void aTileRemovedAtOpenRefusesTheManifestAtTheTile() throws Exception {
    String path = StoredKind.SNAPSHOT.path(tileDigest(0));
    var store = deleteOnOpen(path);

    assertFinding(
        ColumnProbe.answer(store, params(manifest, ABSENT)),
        new Finding.Named(Code.MANIFEST, Cause.MISSING_TILE, new Place.WholeFile(path), manifest));
  }

  @Test
  void aRegistryRemovedAtOpenIsUnknown() throws Exception {
    assertFinding(
        ColumnProbe.answer(deleteOnOpen(REGISTRY_PATH), params(manifest, REGISTRY)),
        new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, REGISTRY));
  }

  @Test
  void anotherReadFailureCarriesItsPathAndCause() {
    String tile = StoredKind.SNAPSHOT.path(tileDigest(0));
    var denied = new AccessDeniedException(tile);
    var store =
        new SnapshotStore(
            site,
            null,
            path -> {
              if (path.equals(site.resolve(tile))) throw denied;
              return Files.readAllBytes(path);
            });

    var failure =
        assertThrows(
            EngineIoException.class, () -> ColumnProbe.answer(store, params(manifest, ABSENT)));
    assertEquals(tile, failure.path());
    assertEquals(denied, failure.getCause());
  }

  @Test
  void interruptingATileReadStopsBeforeOpeningTheNextTile() throws Exception {
    Path firstTile = site.resolve(StoredKind.SNAPSHOT.path(tileDigest(0)));
    var opened = new ArrayList<Path>();
    var reading = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var store =
        new SnapshotStore(
            site,
            null,
            path -> {
              opened.add(site.relativize(path));
              byte[] bytes = Files.readAllBytes(path);
              if (path.equals(firstTile)) {
                reading.countDown();
                waitDuringRead(release);
              }
              return bytes;
            });
    var answer = new FutureTask<>(() -> ColumnProbe.answer(store, params(manifest, REGISTRY)));
    Thread loader = Thread.ofPlatform().daemon().start(answer);
    try {
      assertTrue(reading.await(10, TimeUnit.SECONDS), "the first tile read did not start");
      loader.interrupt();
      var failure = assertThrows(ExecutionException.class, () -> answer.get(10, TimeUnit.SECONDS));
      assertInstanceOf(InterruptedException.class, failure.getCause());
      assertEquals(List.of(Path.of(manifestPath()), site.relativize(firstTile)), opened);
    } finally {
      release.countDown();
    }
  }

  /// Models a read that completes with the interruption pending.
  private static void waitDuringRead(CountDownLatch release) {
    try {
      release.await();
    } catch (InterruptedException _) {
      Thread.currentThread().interrupt();
    }
  }

  private String manifestPath() {
    return ManifestFile.DIRECTORY + "/" + manifest + ".json";
  }

  /// Delete at the read boundary, after a snapshot or manifest file was selected.
  private SnapshotStore deleteOnOpen(String relative) {
    Path selected = site.resolve(relative);
    return new SnapshotStore(
        site,
        null,
        path -> {
          if (path.equals(selected)) Files.delete(path);
          return Files.readAllBytes(path);
        });
  }

  private static void assertFinding(SceneReply reply, Finding expected) {
    assertEquals(
        new SceneReply.Refused(SceneReply.INVALID_PARAMS, "Invalid params", Optional.of(expected)),
        reply);
  }

  private static String tileDigest(int cx) {
    return StoreReader.digest(airTile(cx).toBytes());
  }

  /// One bounded column makes successful reads observable without depending on planned cells.
  private static JsonValue params(String snapshot, String registry) {
    return new JsonObject(
        Map.of(
            "snapshot", new JsonString("sha256:" + snapshot),
            "registry", new JsonString("sha256:" + registry),
            "columns",
                new JsonArray(
                    List.of(
                        new JsonObject(
                            Map.of(
                                "x",
                                new JsonInteger(0),
                                "z",
                                new JsonInteger(0),
                                "minY",
                                new JsonInteger(0),
                                "maxY",
                                new JsonInteger(15))))),
            "blockIds", new JsonArray(List.of(new JsonString("minecraft:stone")))));
  }

  private static Snapshot airTile(int cx) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(cx, 0), List.of(AIR), List.of(new SnapshotChunk.Run(0, 4096)));
    return new Snapshot(
        "minecraft:overworld", 1, 0, 16, new Snapshot.Area(cx, 0, 1, 1), List.of(chunk));
  }
}
