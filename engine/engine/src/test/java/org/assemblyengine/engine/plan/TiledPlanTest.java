package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.StoredResolution;
import org.assemblyengine.engine.store.LockHolder;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.engine.store.TestManifests;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins `ae plan`, an editor compile and the resolution of a selector over a manifest: a tiled
/// snapshot plans the plan of any snapshot with its view but for `info.snapshot`, a finding about
/// the snapshot is placed at the manifest, a selector resolves across both directories, and a plan
/// holds the store's plan lock, creating no lock file but its own.
class TiledPlanTest {
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final Path TILED =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tiled-snapshots");
  private static final Path POOL = TILED.resolve("pool");
  private static final Path SELECT_LOOKUP = TILED.resolve("select-lookup");
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [31, 15, 15]
        }
      }
      """;
  // A floor across the edge of the chunks [0, 0] and [1, 0].
  private static final String FLOOR =
      """
      cells floor {
        box = {
          min = [14, 0, 0]
          max = [17, 0, 0]
        }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path tiledSite;
  @TempDir Path untiledSite;

  private static void write(Path site, String path, byte[] bytes) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  private static String registry(Path site) throws IOException {
    byte[] bytes = PlanData.registry().toBytes();
    String digest = StoreReader.digest(bytes);
    write(site, StoredKind.REGISTRY.path(digest), bytes);
    return digest;
  }

  private static void designs(Path site) throws IOException {
    write(site, "site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    write(site, "floor.ae", FLOOR.getBytes(StandardCharsets.UTF_8));
  }

  private static Snapshot air(String dimension, long tick, int cx, int count) {
    var chunks = new ArrayList<SnapshotChunk>();
    for (int i = 0; i < count; i++) {
      chunks.add(PlanData.air(cx + i, 0, 16));
    }
    return new Snapshot(dimension, tick, 0, 16, new Snapshot.Area(cx, 0, count, 1), chunks);
  }

  private static Planned plan(Path site, String snapshot, String registry) throws IOException {
    Outcome<Planned> outcome =
        new Planner(site, BUILD).plan(new DigestPrefix(snapshot), new DigestPrefix(registry));
    return assertInstanceOf(Planned.class, assertInstanceOf(Outcome.Done.class, outcome).value());
  }

  private static Map<String, String> files(Path directory) throws IOException {
    var files = new TreeMap<String, String>();
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            directory.relativize(file).toString(),
            Files.readString(file, StandardCharsets.ISO_8859_1));
      }
    }
    return files;
  }

  private static List<String> entries(Path directory) throws IOException {
    try (Stream<Path> listed = Files.list(directory)) {
      return listed.map(entry -> entry.getFileName().toString()).sorted().toList();
    }
  }

  @Test
  void aManifestPlansThePlanOfAStoredSnapshotWithItsViewButForInfoSnapshot() throws IOException {
    designs(untiledSite);
    designs(tiledSite);
    byte[] whole = air("minecraft:overworld", 100, 0, 2).toBytes();
    String stored = StoreReader.digest(whole);
    write(untiledSite, StoredKind.SNAPSHOT.path(stored), whole);
    // The same two chunks as two tiles of their own, read at other ticks.
    String manifest =
        TestManifests.store(
            tiledSite,
            List.of(air("minecraft:overworld", 300, 0, 1), air("minecraft:overworld", 200, 1, 1)));

    Planned untiled = plan(untiledSite, stored, registry(untiledSite));
    Planned tiled = plan(tiledSite, manifest.substring(0, 6), registry(tiledSite));

    assertEquals(untiled.planId(), tiled.planId());
    assertEquals(List.of(), tiled.findings());
    Map<String, String> tiledFiles = files(tiledSite.resolve(tiled.path()));
    Map<String, String> untiledFiles = files(untiledSite.resolve(untiled.path()));
    String tiledManifest = tiledFiles.get("manifest.json");
    assertTrue(tiledManifest.contains("\"snapshot\":\"sha256:" + manifest + "\""));
    assertNotEquals(untiledFiles, tiledFiles);
    tiledFiles.put("manifest.json", tiledManifest.replace(manifest, stored));
    assertEquals(untiledFiles, tiledFiles);
  }

  @Test
  void aManifestOfAnotherDimensionIsPlacedAtTheManifestAndGivesTheSiteNoCells() throws IOException {
    designs(tiledSite);
    String manifest =
        TestManifests.store(
            tiledSite,
            List.of(air("minecraft:the_nether", 5, 0, 1), air("minecraft:the_nether", 5, 1, 1)));

    Planned planned = plan(tiledSite, manifest.substring(0, 5), registry(tiledSite));

    Finding finding = planned.findings().getFirst();
    assertEquals(1, planned.findings().size());
    assertEquals("AE8003 other_dimension", finding.code().text() + " " + finding.cause().text());
    assertEquals(manifest.substring(0, 5), ((Finding.Named) finding).name());
    assertEquals(new Place.WholeFile(".ae/manifests/" + manifest + ".json"), finding.place());
    assertFalse(Files.exists(tiledSite.resolve(planned.path()).resolve("cells")));
  }

  @Test
  void aPlanHoldsThePlanLockWhileItWritesAndCreatesNoLockFileButItsOwn() throws IOException {
    designs(tiledSite);
    String manifest = TestManifests.store(tiledSite, List.of(air("minecraft:overworld", 7, 0, 2)));
    String registry = registry(tiledSite);
    Path lock = tiledSite.resolve(".ae/snapshots/.plan.lock");
    var held = new boolean[1];

    new Planner(tiledSite, BUILD)
        .plan(new DigestPrefix(manifest), new DigestPrefix(registry), () -> held[0] = held(lock));

    assertTrue(held[0], "the plan lock is held before the plan is written");
    assertFalse(held(lock), "the plan lock is released once the plan is written");
    List<String> store = entries(tiledSite.resolve(".ae/snapshots"));
    assertEquals(".plan.lock", store.getFirst());
    assertEquals(2, store.size());
  }

  @Test
  void aStagedPlanHoldsThePlanLockWhileItWrites() throws IOException {
    designs(tiledSite);
    String manifest = TestManifests.store(tiledSite, List.of(air("minecraft:overworld", 7, 0, 2)));
    String registry = registry(tiledSite);
    Path lock = tiledSite.resolve(".ae/snapshots/.plan.lock");
    var held = new boolean[1];

    new Planner(tiledSite, BUILD)
        .plan(
            new DigestPrefix(manifest),
            new DigestPrefix(registry),
            100,
            () -> held[0] = held(lock));

    assertTrue(held[0], "the plan lock is held before the plan is written");
    assertFalse(held(lock), "the plan lock is released once the plan is written");
  }

  @Test
  void aPlanOfASiteWithNoStoreTakesNoLockAndCreatesNoStore() throws IOException {
    designs(tiledSite);
    String manifest = TestManifests.store(tiledSite, List.of(air("minecraft:overworld", 7, 0, 1)));
    String registry = registry(tiledSite);
    deleteTree(tiledSite.resolve(".ae/snapshots"));

    Outcome<Planned> outcome =
        new Planner(tiledSite, BUILD).plan(new DigestPrefix(manifest), new DigestPrefix(registry));

    var refused = assertInstanceOf(Outcome.Refused.class, outcome);
    assertEquals("missing_tile", ((Finding) refused.findings().getFirst()).cause().text());
    assertFalse(Files.exists(tiledSite.resolve(".ae/snapshots")));
  }

  @Test
  void anEditorCompileOfAManifestRecordsTheManifestAsItsSnapshotInput() throws Exception {
    designs(tiledSite);
    String manifest = TestManifests.store(tiledSite, List.of(air("minecraft:overworld", 7, 0, 2)));
    String registry = registry(tiledSite);
    String path = ".ae/manifests/" + manifest + ".json";

    EditorResult result =
        new Engine(tiledSite)
            .compileForEditor(
                new EditorInputs(
                    Optional.of(new DigestPrefix(manifest.substring(0, 8))),
                    Optional.of(new DigestPrefix(registry))),
                Map.of());

    assertEquals(
        new EditorResult.Stored.Loaded(manifest.substring(0, 8), manifest, path),
        result.status().snapshot());
    assertEquals(path, snapshotInput(result).path());
    assertFalse(Files.exists(tiledSite.resolve(".ae/snapshots/.plan.lock")));

    // A compile with no registry dump selected runs only the checks that need no snapshot, and
    // still records the manifest it read.
    EditorResult sourceOnly =
        new Engine(tiledSite)
            .compileForEditor(
                new EditorInputs(Optional.of(new DigestPrefix(manifest)), Optional.empty()),
                Map.of());

    assertEquals(path, snapshotInput(sourceOnly).path());
  }

  @Test
  void anEngineReusesTheManifestItLoadedUntilAFileOfItChangesItsTime() throws Exception {
    designs(tiledSite);
    String manifest = TestManifests.store(tiledSite, List.of(air("minecraft:overworld", 7, 0, 2)));
    String registry = registry(tiledSite);
    var inputs =
        new EditorInputs(
            Optional.of(new DigestPrefix(manifest)), Optional.of(new DigestPrefix(registry)));
    var engine = new Engine(tiledSite);
    EditorResult first = engine.compileForEditor(inputs, Map.of());
    assertInstanceOf(EditorResult.Stored.Loaded.class, first.status().snapshot());

    // The tile gets other bytes of its size and keeps its time: a compile that read it again would
    // refuse the snapshot, and one that reuses what it loaded does not.
    Path tile = StoredNames.first(tiledSite.resolve(".ae/snapshots"));
    FileTime time = Files.getLastModifiedTime(tile);
    byte[] bytes = Files.readAllBytes(tile);
    Files.write(tile, new byte[bytes.length]);
    Files.setLastModifiedTime(tile, time);

    assertSameCompile(first, engine.compileForEditor(inputs, Map.of()));
    // Another engine has loaded nothing, so it reads the tile and refuses it.
    EditorResult fresh = new Engine(tiledSite).compileForEditor(inputs, Map.of());
    assertInstanceOf(EditorResult.Stored.Unusable.class, fresh.status().snapshot());

    // A new time makes the same engine read the tile again, and it is refused.
    Files.setLastModifiedTime(tile, FileTime.fromMillis(time.toMillis() + 5_000));
    EditorResult changed = engine.compileForEditor(inputs, Map.of());
    assertInstanceOf(EditorResult.Stored.Unusable.class, changed.status().snapshot());

    // The refusal left the entry: the tile as it was, with the time the entry recorded, is reused.
    Files.write(tile, bytes);
    Files.setLastModifiedTime(tile, time);
    assertSameCompile(first, engine.compileForEditor(inputs, Map.of()));
  }

  // The parts of an editor result that say what a compile found and read.
  private static void assertSameCompile(EditorResult expected, EditorResult actual) {
    assertEquals(expected.status(), actual.status());
    assertEquals(expected.findings(), actual.findings());
    assertEquals(expected.inputs(), actual.inputs());
  }

  private static EditorResult.Input snapshotInput(EditorResult result) {
    return result.inputs().orElseThrow().stream()
        .filter(each -> each.kind().equals("snapshot"))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aSelectorResolvesAcrossBothDirectoriesAndNamesOnlyFilesNamedByADigest() throws IOException {
    // The site of the select-lookup case of the tiled snapshots fixtures, whose candidates for the
    // prefix 1 that case states, and a file beside its manifest 5dec65 whose name is no digest.
    for (String line : Files.readAllLines(SELECT_LOOKUP.resolve("site.txt"))) {
      String[] parts = line.split(" ", -1);
      String kind = parts[0].equals("snapshot") ? "snapshots" : "manifests";
      Path pooled = POOL.resolve(kind).resolve(parts[1] + ".json");
      write(tiledSite, ".ae/" + kind + "/" + parts[1] + ".json", Files.readAllBytes(pooled));
    }
    write(tiledSite, ".ae/snapshots/5dec65.json", new byte[] {'{', '}'});
    var engine = new Engine(tiledSite);

    String manifest = "5dec65fe96e26e9308ec2adc008dc7d0fc880b33418b7ae3f5c0e2725130971e";
    assertEquals(
        new StoredResolution.Resolved(manifest, ".ae/manifests/" + manifest + ".json"),
        engine.resolveSnapshot(new DigestPrefix("5dec65")));
    assertEquals(
        new StoredResolution.Rejected(
            Cause.AMBIGUOUS,
            List.of(
                "111e99b6ef621820656875aed436db41723920b4bb80e88ae8629d17e7468daa",
                "133cfa0f52f78e27cf4c0ae661039a767315933d36a503ac8a08bb33f48a78ad",
                "15805e601ca39741f598775249796f7e51ea4aa99597c4789272163a1c1ecb55",
                "1d7c152efc581a6342f960d7d5362110372f30845ff3e5a19351e8a87c1c0efd")),
        engine.resolveSnapshot(new DigestPrefix("1")));
  }

  // Whether a lock on the file is held, asked of another process, which sees the operating system's
  // lock as a prune would.
  private static boolean held(Path file) {
    try {
      return LockHolder.held(file);
    } catch (IOException e) {
      throw new AssertionError(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new AssertionError(e);
    }
  }

  /// One way of running `ae plan`.
  @FunctionalInterface
  private interface PlanRun {
    Outcome<Planned> run(Planner planner, DigestPrefix snapshot, DigestPrefix registry)
        throws IOException;
  }

  @Test
  void aPlanTakesItsLockBeforeItSelectsTheSnapshot() throws Exception {
    assertSelectsUnderTheLock(Planner::plan);
  }

  @Test
  void aStagedPlanTakesItsLockBeforeItSelectsTheSnapshot() throws Exception {
    assertSelectsUnderTheLock(
        (planner, snapshot, registry) -> planner.plan(snapshot, registry, 100));
  }

  // A prune holds the plan lock while a plan starts. The plan waits for it before it selects its
  // snapshot, so the snapshot the prune removes meanwhile is one the plan never reads, and the
  // plan refuses its selector rather than publish a name for a file that is gone.
  private void assertSelectsUnderTheLock(PlanRun run) throws Exception {
    designs(tiledSite);
    byte[] whole = air("minecraft:overworld", 100, 0, 2).toBytes();
    String stored = StoreReader.digest(whole);
    Path file = tiledSite.resolve(StoredKind.SNAPSHOT.path(stored));
    write(tiledSite, StoredKind.SNAPSHOT.path(stored), whole);
    String registry = registry(tiledSite);
    Path lock = tiledSite.resolve(".ae/snapshots/.plan.lock");
    Files.write(lock, new byte[0]);
    var planner = new Planner(tiledSite, BUILD);

    try (var prune = LockHolder.exclusive(lock)) {
      CompletableFuture<Outcome<Planned>> planned =
          CompletableFuture.supplyAsync(() -> {
            try {
              return run.run(planner, new DigestPrefix(stored), new DigestPrefix(registry));
            } catch (IOException e) {
              throw new UncheckedIOException(e);
            }
          });
      // Long enough for a plan that does not wait to have read the snapshot.
      assertThrows(TimeoutException.class, () -> planned.get(2, TimeUnit.SECONDS));

      Files.delete(file);
      prune.release();
      Outcome<Planned> outcome = planned.get(60, TimeUnit.SECONDS);

      var refused = assertInstanceOf(Outcome.Refused.class, outcome);
      Finding finding = (Finding) refused.findings().getFirst();
      assertEquals("AE8003 unknown", finding.code().text() + " " + finding.cause().text());
    }
  }

  private static void deleteTree(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
