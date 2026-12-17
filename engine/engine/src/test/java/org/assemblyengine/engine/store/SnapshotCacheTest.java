package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the cache of an editor session: a load is reused while every file it read keeps its size
/// and modification time, whichever of its files changed, a session holds one entry, and a selector
/// or a load that is refused leaves the entry as it was. A reload is told from a reuse by the load
/// being another object, and a reuse of a file whose bytes were replaced by others of the same size
/// and time shows that nothing was read.
class SnapshotCacheTest {
  private static final int LAST_TILE_INDEX = 2;
  private static final int SELECTED_TILE_X = 4;
  private static final int SELECTED_TILE_TICK = 5;
  private static final int KNOWN_CELL_X = 17;
  private static final int WORLD_ORIGIN = 0;
  private static final int UNKNOWN_CELL_X = -1;
  private static final int FAR_UNKNOWN_CELL_X = -2;
  private static final int UNKNOWN_CELL_Y = 3;
  private static final int UNKNOWN_CELL_Z = 4;
  private static final int MAX_WORLD_X = 47;
  private static final int MAX_WORLD_Y = 15;
  private static final int MAX_WORLD_Z = 15;
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final FileTime THEN = FileTime.fromMillis(1_000_000_000_000L);
  private static final FileTime LATER = FileTime.fromMillis(1_000_000_001_000L);

  @TempDir Path site;

  private final SnapshotCache cache = new SnapshotCache();

  // One all-air chunk at cx, read at tick, so that two of them have other digests.
  private static Snapshot tile(int cx, long tick) {
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(cx, 0), List.of(AIR), List.of(new SnapshotChunk.Run(0, 16 * 256)));
    return new Snapshot(
        "minecraft:overworld", tick, 0, 16, new Snapshot.Area(cx, 0, 1, 1), List.of(chunk));
  }

  private SnapshotStore cached() {
    return new SnapshotStore(site, cache);
  }

  private String stored(Snapshot snapshot) throws IOException {
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Path file = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
    Files.setLastModifiedTime(file, THEN);
    return digest;
  }

  // A manifest of three tiles at cx 0, 1 and 2, every file with the same modification time.
  private String manifest() throws IOException {
    String digest = TestManifests.store(site, List.of(tile(0, 5), tile(1, 6), tile(2, 7)));
    try (var files = Files.walk(site)) {
      for (Path file : files.filter(Files::isRegularFile).toList()) {
        Files.setLastModifiedTime(file, THEN);
      }
    }
    return digest;
  }

  private SnapshotLoad load(SnapshotStore store, String selector) throws Exception {
    var done = assertInstanceOf(Outcome.Done.class, store.loadSnapshot(new DigestPrefix(selector)));
    return (SnapshotLoad) done.value();
  }

  // The code and cause of the one finding a cached store refuses the selector with.
  private String refusal(String selector) throws Exception {
    var refused =
        assertInstanceOf(Outcome.Refused.class, cached().loadSnapshot(new DigestPrefix(selector)));
    var finding = (Finding) refused.findings().getFirst();
    return finding.code().text() + " " + finding.cause().text();
  }

  private static void stamp(Path file, FileTime time) throws IOException {
    Files.setLastModifiedTime(file, time);
  }

  @Test
  void anUnchangedStoredSnapshotIsReusedAndWithoutTheCacheItIsReadEachTime() throws Exception {
    String digest = stored(tile(0, 5));

    SnapshotLoad first = load(cached(), digest);

    assertSame(first, load(cached(), digest));
    assertSame(first, load(cached(), digest.substring(0, 6)));
    // The control: a store with no cache reads the file again.
    assertNotSame(first, load(new SnapshotStore(site), digest));
  }

  @Test
  void aLoadNamesEveryFileItReadTheSelectedFileFirstAndTheTilesInTheManifestsOrder()
      throws Exception {
    String digest = stored(tile(0, 5));
    assertEquals(List.of(".ae/snapshots/" + digest + ".json"), load(cached(), digest).files());

    String manifest = manifest();
    SnapshotLoad tiled = load(cached(), manifest);

    var expected = new ArrayList<String>();
    expected.add(".ae/manifests/" + manifest + ".json");
    for (int cx = 0; cx < 3; cx++) {
      expected.add(StoredKind.SNAPSHOT.path(StoreReader.digest(tile(cx, 5 + cx).toBytes())));
    }
    assertEquals(expected, tiled.files());
  }

  @Test
  void aTiledLoadRetainsCheckedBytesAfterFilesAndReturnedCopiesChange() throws Exception {
    String manifest = manifest();
    SnapshotLoad held = load(cached(), manifest);
    Map<String, byte[]> captured = held.capturedFiles();
    assertEquals(held.files(), List.copyOf(captured.keySet()));
    String tile = held.files().get(LAST_TILE_INDEX);
    byte[] original = captured.get(tile).clone();
    Files.write(site.resolve(tile), new byte[] {1, 2, 3});
    captured.get(tile)[0] ^= 1;

    assertArrayEquals(original, held.capturedFiles().get(tile));
  }

  @Test
  void capturedSnapshotsAreRevalidatedWithoutReadingTheirFiles() throws Exception {
    String single = stored(tile(SELECTED_TILE_X, SELECTED_TILE_TICK));
    SnapshotLoad one = load(cached(), single);
    assertTrue(SnapshotLoad.restore(one.path(), one.capturedFiles()).isPresent());

    SnapshotLoad tiled = load(cached(), manifest());
    var held = new TreeMap<>(tiled.capturedFiles());
    for (String path : held.keySet()) Files.delete(site.resolve(path));
    assertEquals(
        tiled.snapshot(), SnapshotLoad.restore(tiled.path(), held).orElseThrow().snapshot());
    String tile = tiled.files().get(LAST_TILE_INDEX);
    byte[] original = held.get(tile);
    held.put(tile, new byte[] {1, 2, 3});
    assertTrue(SnapshotLoad.restore(tiled.path(), held).isEmpty());
    held.put(tile, original);
    held.remove(tile);
    assertTrue(SnapshotLoad.restore(tiled.path(), held).isEmpty());
    held.put(tile, original);
    held.put("extra", new byte[] {0});
    assertTrue(SnapshotLoad.restore(tiled.path(), held).isEmpty());
  }

  @Test
  void solverWorldUsesRetainedTilesAndReportsUnknownCells() throws Exception {
    SnapshotLoad tiled = load(cached(), manifest());
    var held = new TreeMap<String, EditorResult.Source>();
    tiled.capturedFiles().forEach((path, bytes) -> held.put(path, new EditorResult.Source(bytes)));
    for (String path : held.keySet()) Files.delete(site.resolve(path));
    var selected = new EditorResult.WorldSelection.Selected(tiled.path(), held);
    var world = Engine.capturedWorld(selected).orElseThrow();
    assertEquals("minecraft:air", world.block(KNOWN_CELL_X, WORLD_ORIGIN, WORLD_ORIGIN));
    assertEquals(
        "Unknown cell at -1,0,0",
        assertThrows(
                IllegalStateException.class,
                () -> world.block(UNKNOWN_CELL_X, WORLD_ORIGIN, WORLD_ORIGIN))
            .getMessage());
    assertEquals(
        "Unknown cell at 0,-1,0",
        assertThrows(
                IllegalStateException.class,
                () -> world.block(WORLD_ORIGIN, UNKNOWN_CELL_X, WORLD_ORIGIN))
            .getMessage());
    var absent = Engine.capturedWorld(new EditorResult.WorldSelection.Absent()).orElseThrow();
    assertEquals(
        "Unknown cell at -2,3,4",
        assertThrows(
                IllegalStateException.class,
                () -> absent.block(FAR_UNKNOWN_CELL_X, UNKNOWN_CELL_Y, UNKNOWN_CELL_Z))
            .getMessage());
    held.remove(held.firstKey());
    assertTrue(
        Engine.capturedWorld(new EditorResult.WorldSelection.Selected(tiled.path(), held))
            .isEmpty());
  }

  @Test
  void solverPhysicsUsesRetainedTilesAndRequiresASelectedRegistry() throws Exception {
    SnapshotLoad tiled = load(cached(), manifest());
    var held = new TreeMap<String, EditorResult.Source>();
    tiled.capturedFiles().forEach((path, bytes) -> held.put(path, new EditorResult.Source(bytes)));
    var selected = new EditorResult.WorldSelection.Selected(tiled.path(), held);
    var absentRegistry =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(
                WORLD_ORIGIN, WORLD_ORIGIN, WORLD_ORIGIN, MAX_WORLD_X, MAX_WORLD_Y, MAX_WORLD_Z),
            Map.of(),
            Optional.of(selected),
            Optional.of(new EditorResult.RegistrySelection.Absent()));
    var load =
        new EditorResult.RegisteredLoad(
            Map.of(), List.of(), Optional.empty(), Optional.of(Map.of()), Optional.of(Map.of()));
    var metadata = new EditorResult.Metadata(List.of(), Map.of(), List.of());
    assertTrue(Engine.capturedSolverInputs(load, metadata, absentRegistry).isEmpty());
    byte[] registry =
        Files.readAllBytes(
            Path.of(
                System.getProperty("assembly.fixtureRoot"),
                "lowering",
                "base",
                "site",
                ".ae",
                "registry",
                "9e134178abf5e090afd0c2c90c098a7ca2ed5307df56df6b69ba9364ffee5e15.json"));
    var constraints =
        new EditorResult.SiteConstraints(
            absentRegistry.bounds(),
            Map.of(),
            Optional.of(selected),
            Optional.of(
                new EditorResult.RegistrySelection.Selected(
                    "registry", new EditorResult.Source(registry))));
    var inputs = Engine.capturedSolverInputs(load, metadata, constraints).orElseThrow();
    for (String path : held.keySet()) Files.delete(site.resolve(path));
    assertEquals("minecraft:air", inputs.world().block(KNOWN_CELL_X, WORLD_ORIGIN, WORLD_ORIGIN));
    assertEquals(
        List.of(),
        inputs
            .stranded()
            .apply(
                List.of(new CapturedSolverInputs.Cell(KNOWN_CELL_X, WORLD_ORIGIN, WORLD_ORIGIN))));
    assertEquals(
        "Unknown cell at -1,0,0",
        assertThrows(
                IllegalStateException.class,
                () ->
                    inputs
                        .stranded()
                        .apply(
                            List.of(
                                new CapturedSolverInputs.Cell(
                                    UNKNOWN_CELL_X, WORLD_ORIGIN, WORLD_ORIGIN))))
            .getMessage());
  }

  @Test
  void aTiledSnapshotIsReusedUntilAnyOneOfItsFilesChangesItsTime() throws Exception {
    String manifest = manifest();
    SnapshotLoad kept = load(cached(), manifest);
    assertSame(kept, load(cached(), manifest));

    List<String> files = kept.files();
    assertEquals(4, files.size());
    // Each file in turn: the manifest, then the first, middle and last tile.
    for (String file : files) {
      SnapshotLoad before = load(cached(), manifest);
      assertSame(before, load(cached(), manifest));

      stamp(site.resolve(file), LATER);
      SnapshotLoad after = load(cached(), manifest);

      assertNotSame(before, after, file);
      assertSame(after, load(cached(), manifest), file);
    }
  }

  @Test
  void aFileThatChangesItsSizeButNotItsTimeIsNotReused() throws Exception {
    String digest = stored(tile(0, 5));
    SnapshotLoad kept = load(cached(), digest);
    Path file = site.resolve(kept.path());

    // Another length, the same time: the reader reads the file again and refuses its bytes.
    Files.write(file, new byte[] {'{', '}', '\n'});
    stamp(file, THEN);

    assertEquals("AE8003 not_canonical", refusal(digest));
  }

  @Test
  void aFileThatKeepsItsSizeAndTimeIsReusedWithoutBeingRead() throws Exception {
    String digest = stored(tile(0, 5));
    SnapshotLoad kept = load(cached(), digest);
    Path file = site.resolve(kept.path());

    // The same length and time with other bytes, which a read would refuse.
    byte[] same = new byte[(int) Files.size(file)];
    Files.write(file, same);
    stamp(file, THEN);

    assertSame(kept, load(cached(), digest));
  }

  @Test
  void aSessionHoldsOneEntryAndEachLoadOfAnotherFileReplacesIt() throws Exception {
    String first = stored(tile(0, 5));
    String second = stored(tile(1, 6));

    SnapshotLoad one = load(cached(), first);
    SnapshotLoad two = load(cached(), second);
    SnapshotLoad again = load(cached(), first);

    assertNotSame(two, one);
    assertNotSame(one, again);
    assertSame(again, load(cached(), first));
    assertNotSame(again, load(cached(), second));
  }

  @Test
  void aSelectorThatNamesNoFileOrSeveralIsRefusedAndLeavesTheEntry() throws Exception {
    // Seventeen snapshots hold two whose digests start with the same digit.
    var byDigit = new TreeMap<Character, List<String>>();
    for (int cx = 0; cx < 17; cx++) {
      String digest = stored(tile(cx, 5));
      byDigit.computeIfAbsent(digest.charAt(0), _ -> new ArrayList<>()).add(digest);
    }
    List<String> shared =
        byDigit.values().stream().filter(digests -> digests.size() > 1).findFirst().orElseThrow();
    // Whichever of the two the entry holds, the shared prefix is refused and the entry stays.
    for (String digest : shared.subList(0, 2)) {
      SnapshotLoad held = load(cached(), digest);

      assertEquals("AE8003 ambiguous", refusal(digest.substring(0, 1)));
      assertSame(held, load(cached(), digest));
    }

    String kept = shared.getFirst();
    SnapshotLoad entry = load(cached(), kept);

    // The file is removed and put back with the stamp it had: the lookup refuses it meanwhile,
    // whatever the entry holds, and the entry is reused after.
    Path file = site.resolve(entry.path());
    byte[] bytes = Files.readAllBytes(file);
    Files.delete(file);
    assertEquals("AE8003 unknown", refusal(kept));
    Files.write(file, bytes);
    stamp(file, THEN);
    assertSame(entry, load(cached(), kept));
  }

  @Test
  void aLoadTheReaderRefusesLeavesTheEntry() throws Exception {
    String digest = stored(tile(0, 5));
    SnapshotLoad entry = load(cached(), digest);

    // A manifest that lists a tile the store does not have.
    String manifest = TestManifests.store(site, List.of(tile(3, 8), tile(4, 9)));
    Files.delete(site.resolve(StoredKind.SNAPSHOT.path(StoreReader.digest(tile(4, 9).toBytes()))));
    assertEquals("AE8017 missing_tile", refusal(manifest));
    assertSame(entry, load(cached(), digest));

    // A stored snapshot whose name is not the digest of its bytes.
    String misnamed = "e".repeat(64);
    Files.write(site.resolve(StoredKind.SNAPSHOT.path(misnamed)), tile(5, 5).toBytes());
    assertEquals("AE8003 misnamed", refusal(misnamed));
    assertSame(entry, load(cached(), digest));
  }

  @Test
  void aRefusedLoadAfterAChangedFileKeepsTheOldEntryButItIsNotReusedWhileTheFileDiffers()
      throws Exception {
    String manifest = manifest();
    SnapshotLoad entry = load(cached(), manifest);
    String tile = entry.files().get(2);
    Path file = site.resolve(tile);
    byte[] bytes = Files.readAllBytes(file);

    // A tile rewritten with other bytes of the same length is refused as the tile's own digest no
    // longer names it, and the manifest is refused.
    Files.write(file, new byte[bytes.length]);
    stamp(file, LATER);
    assertEquals("AE8017 tile_refused", refusal(manifest));

    // Put back as it was, the stamp is the one the entry recorded and the entry is reused.
    Files.write(file, bytes);
    stamp(file, THEN);
    assertSame(entry, load(cached(), manifest));
  }

  @Test
  void aLoadThatCannotBeStampedLeavesNoEntry() throws Exception {
    String first = stored(tile(0, 5));
    String second = stored(tile(1, 6));
    SnapshotLoad entry = load(cached(), first);
    SnapshotLoad other = load(new SnapshotStore(site), second);

    // The file is gone by the time the load is kept, and the entry it replaces goes with it.
    Files.delete(site.resolve(other.path()));
    cache.keep(site, other);

    assertNotSame(entry, load(cached(), first));
  }

  @Test
  void aLoadWhoseSelectedFileCannotBeStampedIsNotReusedOnceTheFileIsBack() throws Exception {
    String digest = stored(tile(0, 5));
    SnapshotLoad read = load(new SnapshotStore(site), digest);
    Path file = site.resolve(read.path());
    byte[] bytes = Files.readAllBytes(file);

    // The file is gone when the load is kept, so nothing records what it was.
    Files.delete(file);
    cache.keep(site, read);
    Files.write(file, bytes);
    stamp(file, LATER);

    assertNotSame(read, load(cached(), digest));
  }

  @Test
  void aManifestThatCannotBeStampedIsNotReusedOnceItIsBackBesideTilesThatCanBe() throws Exception {
    String manifest = manifest();
    SnapshotLoad read = load(new SnapshotStore(site), manifest);
    Path file = site.resolve(read.path());
    byte[] bytes = Files.readAllBytes(file);

    // Every tile still has its stamp, so only the manifest's own file can tell.
    Files.delete(file);
    cache.keep(site, read);
    Files.write(file, bytes);
    stamp(file, LATER);

    assertNotSame(read, load(cached(), manifest));
  }

  @Test
  void aTileOfTheKeptManifestThatIsRemovedIsReadAgainAndRefusedWhicheverTileItIs()
      throws Exception {
    String manifest = manifest();
    SnapshotLoad kept = load(cached(), manifest);

    // The manifest is still there and selectable, so only the stamp of the tile can tell.
    for (String tile : kept.files().subList(1, 4)) {
      Path file = site.resolve(tile);
      byte[] bytes = Files.readAllBytes(file);
      Files.delete(file);
      assertEquals("AE8017 missing_tile", refusal(manifest), tile);

      // The refusal left the entry, which is reused once the tile is back with its stamp.
      Files.write(file, bytes);
      stamp(file, THEN);
      assertSame(kept, load(cached(), manifest), tile);
    }
  }

  @Test
  void aLoadWhoseTileCannotBeStampedIsNeverReusedWhicheverTileItIs() throws Exception {
    String manifest = manifest();
    SnapshotLoad read = load(new SnapshotStore(site), manifest);

    for (String tile : read.files().subList(1, 4)) {
      Path file = site.resolve(tile);
      byte[] bytes = Files.readAllBytes(file);
      // The tile is gone by the time the load is kept: no entry may be kept without it.
      Files.delete(file);
      cache.keep(site, read);
      assertEquals("AE8017 missing_tile", refusal(manifest), tile);

      Files.write(file, bytes);
      stamp(file, THEN);
    }
  }

  @Test
  void aTimeThatMovesByAMillisecondOrLessOrBackwardsIsReadAgainWithTheSizeKept() throws Exception {
    String manifest = manifest();
    SnapshotLoad kept = load(cached(), manifest);

    // Each file in turn, so the moved time is the first, the middle or the last stamp checked.
    for (String file : kept.files()) {
      Path path = site.resolve(file);
      for (FileTime moved :
          List.of(
              FileTime.fromMillis(THEN.toMillis() + 1),
              FileTime.fromMillis(THEN.toMillis() - 1000))) {
        stamp(path, moved);
        assertNotSame(kept, load(cached(), manifest), file + " " + moved);

        stamp(path, THEN);
        kept = load(cached(), manifest);
      }

      // A microsecond, where the file system keeps it.
      FileTime micro = FileTime.from(THEN.to(TimeUnit.MICROSECONDS) + 1, TimeUnit.MICROSECONDS);
      stamp(path, micro);
      if (Files.getLastModifiedTime(path).equals(micro)) {
        assertNotSame(kept, load(cached(), manifest), file + " a microsecond later");
      }
      stamp(path, THEN);
      kept = load(cached(), manifest);
    }
  }

  @Test
  void aStoredFileThatIsALinkIsStampedByTheFileItNames() throws Exception {
    byte[] bytes = tile(0, 5).toBytes();
    String digest = StoreReader.digest(bytes);
    Path outside = Files.createDirectories(site.resolve("elsewhere")).resolve(digest + ".json");
    Files.write(outside, bytes);
    stamp(outside, THEN);
    Path link = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(link.getParent());
    try {
      Files.createSymbolicLink(link, outside);
    } catch (UnsupportedOperationException | IOException e) {
      Assumptions.abort("the file system makes no symbolic links");
    }

    SnapshotLoad kept = load(cached(), digest);
    assertSame(kept, load(cached(), digest));

    stamp(outside, LATER);
    assertNotSame(kept, load(cached(), digest));
  }
}
