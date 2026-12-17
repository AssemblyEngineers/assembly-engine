package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.BoxQuery.Corner;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the cells `ae query` reads from a stored snapshot: runs along x in the order y, z, x, a
/// palette in order of first use, unknown cells that are never air, a manifest read through its
/// tiles, and a box past the cap refused before any file is read.
class BoxReaderTest {
  private static final Path POOL =
      Path.of(System.getProperty("assembly.fixtureRoot"), "query", "pool");
  private static final String SNAPSHOT =
      "a04f1e2ea40b89eef30c09c1913b3af41678df6b17abe3fd25c228c1606cc242";
  private static final String TILE_B =
      "ab36f0120a3631326f1cd2c2052ca3987f5e22b03f3e42e1cef584221d165435";
  private static final String MANIFEST =
      "be2aa29fe5637d9a5576fc8cc07b3ce957f9460bfe4908e9d1f3b0ef302bc10e";
  private static final String CHEST = "minecraft:chest";

  @TempDir Path site;

  @Test
  void aRowIsCutIntoMaximalRunsAndTwoChestsOfDifferentPayloadsAreTwoRuns() throws Exception {
    store("snapshots", SNAPSHOT);

    Queried answer = answered("a04f", new Corner(0, 1, 0), new Corner(15, 1, 2));

    assertEquals("sha256:" + SNAPSHOT, answer.snapshot());
    assertEquals("minecraft:overworld", answer.dimension());
    assertEquals(1000, answer.tick());
    assertEquals(48, answer.cells());
    assertEquals(0, answer.unknown());
    assertEquals(
        List.of(
            new Queried.Content(
                "minecraft:oak_stairs",
                Map.of(
                    "facing",
                    "north",
                    "half",
                    "bottom",
                    "shape",
                    "straight",
                    "waterlogged",
                    "false"),
                Optional.empty()),
            new Queried.Content("minecraft:air", Map.of(), Optional.empty()),
            chest("CgAA"),
            chest("CgAB")),
        answer.palette());
    assertEquals(
        List.of(
            run(0, 0, 2, 1, 0),
            run(1, 3, 15, 1, 0),
            run(1, 0, 15, 1, 1),
            run(1, 0, 4, 1, 2),
            run(2, 5, 5, 1, 2),
            run(3, 6, 6, 1, 2),
            run(1, 7, 15, 1, 2)),
        answer.runs());
  }

  @Test
  void aBoxPastTheSnapshotIsUnknownAndNeverAir() throws Exception {
    store("snapshots", SNAPSHOT);

    Queried answer = answered("a04f", new Corner(100, 0, 100), new Corner(102, 0, 100));

    assertEquals(3, answer.unknown());
    assertEquals(List.of(), answer.palette());
    assertEquals(List.of(new Queried.Run(OptionalInt.empty(), 100, 102, 0, 100)), answer.runs());
  }

  @Test
  void aBoxAtTheLastCoordinateOfAnIntDoesNotWrap() throws Exception {
    store("snapshots", SNAPSHOT);

    Queried answer =
        answered(
            "a04f", new Corner(Integer.MAX_VALUE - 1, 0, 0), new Corner(Integer.MAX_VALUE, 0, 0));

    assertEquals(2, answer.cells());
    assertEquals(2, answer.unknown());
    assertEquals(
        List.of(
            new Queried.Run(OptionalInt.empty(), Integer.MAX_VALUE - 1, Integer.MAX_VALUE, 0, 0)),
        answer.runs());
  }

  @Test
  void aManifestIsReadThroughItsTilesAndKeepsItsLeastTick() throws Exception {
    store("manifests", MANIFEST);
    store("snapshots", SNAPSHOT);
    store("snapshots", TILE_B);

    Queried answer = answered("be2a", new Corner(14, 0, 0), new Corner(17, 1, 0));

    assertEquals("sha256:" + MANIFEST, answer.snapshot());
    assertEquals(1000, answer.tick());
    assertEquals(
        List.of("minecraft:stone", "minecraft:dirt", "minecraft:air"),
        answer.palette().stream().map(Queried.Content::block).toList());
    assertEquals(
        List.of(run(0, 14, 15, 0, 0), run(1, 16, 17, 0, 0), run(2, 14, 17, 1, 0)), answer.runs());
  }

  @Test
  void aBoxPastTheCapIsRefusedBeforeAnyFileIsRead() throws Exception {
    var query = query("a04f", new Corner(0, 0, 0), new Corner(64, 63, 63));

    assertEquals(
        new Outcome.Refused<Queried>(
            List.of(new Finding.Named(Code.QUERY_SIZE, Cause.TOO_LARGE, Place.NONE, query.name()))),
        BoxReader.read(site, query));
  }

  @Test
  void aSelectorThatNamesNoFileIsRefusedByTheDigitsAsGiven() throws Exception {
    store("snapshots", SNAPSHOT);

    var refused =
        assertInstanceOf(
            Outcome.Refused.class,
            BoxReader.read(site, query("d0", new Corner(0, 0, 0), new Corner(1, 1, 1))));

    assertEquals(
        List.of(new Finding.Named(Code.STORED_FILE, Cause.UNKNOWN, Place.NONE, "d0")),
        refused.findings());
  }

  @Test
  void readingWritesNothingToTheSite() throws Exception {
    store("snapshots", SNAPSHOT);
    long before = count();

    answered("a04f", new Corner(0, 0, 0), new Corner(3, 3, 3));

    assertEquals(before, count());
    assertTrue(Files.notExists(site.resolve(".ae/locks")));
  }

  private Queried answered(String selector, Corner min, Corner max) throws Exception {
    var done =
        assertInstanceOf(Outcome.Done.class, BoxReader.read(site, query(selector, min, max)));
    return assertInstanceOf(Queried.class, done.value());
  }

  private static BoxQuery query(String selector, Corner min, Corner max) {
    return new BoxQuery(DigestPrefix.parse(selector).orElseThrow(), min, max);
  }

  private void store(String directory, String digest) throws IOException {
    Path into = site.resolve(".ae").resolve(directory);
    Files.createDirectories(into);
    Files.copy(POOL.resolve(directory).resolve(digest + ".json"), into.resolve(digest + ".json"));
  }

  private long count() throws IOException {
    try (var files = Files.walk(site)) {
      return files.count();
    }
  }

  private static Queried.Content chest(String payload) {
    return new Queried.Content(
        CHEST,
        Map.of("facing", "north", "type", "single", "waterlogged", "false"),
        Optional.of(payload));
  }

  private static Queried.Run run(int content, int fromX, int toX, int y, int z) {
    return new Queried.Run(OptionalInt.of(content), fromX, toX, y, z);
  }
}
