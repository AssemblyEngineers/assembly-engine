package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins rules of a manifest where its fixtures do not reach: tiles that touch along an edge share
/// no chunk, whichever side of the later tile the earlier one is on, tiles that share one corner
/// chunk do, a tile differs from its manifest on either side of its `min_y` and its height, and a
/// height that is no multiple of 16 or a negative tick breaks the schema.
class ManifestFileTest {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  @TempDir Path site;

  // An all-air tile of the box, 16 layers from y 0.
  private static Snapshot tile(int cx, int cz, int countX, int countZ) {
    return tile(cx, cz, countX, countZ, 0, 16);
  }

  private static Snapshot tile(int cx, int cz, int countX, int countZ, long minY, long height) {
    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = 0; z < countZ; z++) {
      for (int x = 0; x < countX; x++) {
        chunks.add(
            new SnapshotChunk.Ok(
                new ChunkPos(cx + x, cz + z),
                List.of(AIR),
                List.of(new SnapshotChunk.Run(0, height * 256))));
      }
    }
    return new Snapshot(
        "minecraft:overworld", 1, minY, height, new Snapshot.Area(cx, cz, countX, countZ), chunks);
  }

  private Outcome<SnapshotLoad> load(List<Snapshot> tiles) throws Exception {
    return load(site, tiles);
  }

  private static Outcome<SnapshotLoad> load(Path site, List<Snapshot> tiles) throws Exception {
    String manifest = TestManifests.store(site, tiles);
    return new SnapshotStore(site).loadSnapshot(new DigestPrefix(manifest));
  }

  private static String cause(Outcome<SnapshotLoad> loaded) {
    assertInstanceOf(Outcome.Refused.class, loaded);
    Finding finding = ((Outcome.Refused<SnapshotLoad>) loaded).findings().getFirst();
    return finding.code().text() + " " + finding.cause().text();
  }

  @Test
  void aTileAboveOrBelowOrTallerOrShorterThanItsManifestDiffers() throws Exception {
    // The manifest takes the header of its first tile, 16 layers from y 0, and the second tile is
    // shifted or sized against it on each side.
    String differs = "AE8017 tile_differs";
    assertEquals(
        differs,
        cause(load(site.resolve("taller"), List.of(tile(0, 0, 1, 1), tile(1, 0, 1, 1, 0, 32)))));
    assertEquals(
        differs,
        cause(load(site.resolve("shorter"), List.of(tile(0, 0, 1, 1, 0, 32), tile(1, 0, 1, 1)))));
    assertEquals(
        differs,
        cause(load(site.resolve("above"), List.of(tile(0, 0, 1, 1), tile(1, 0, 1, 1, 16, 16)))));
    assertEquals(
        differs,
        cause(load(site.resolve("below"), List.of(tile(0, 0, 1, 1), tile(1, 0, 1, 1, -16, 16)))));
  }

  @Test
  void anEarlierTileThatTouchesALaterOneFromTheRightSharesNoChunk() throws Exception {
    // The first tile is the column x 1, z 0 to 1, and the second the chunk x 0, z 1, to its left.
    Outcome<SnapshotLoad> loaded = load(List.of(tile(1, 0, 1, 2), tile(0, 1, 1, 1)));

    assertInstanceOf(Outcome.Done.class, loaded);
    assertEquals(2, ((Outcome.Done<SnapshotLoad>) loaded).value().snapshot().tiles().size());
  }

  @Test
  void anEarlierTileThatTouchesALaterOneAcrossItsLastRowSharesNoChunk() throws Exception {
    // The first tile is the row z 0, x 0 to 1, and the second the chunk x 1, z 1, past that row.
    Outcome<SnapshotLoad> loaded = load(List.of(tile(0, 0, 2, 1), tile(1, 1, 1, 1)));

    assertInstanceOf(Outcome.Done.class, loaded);
  }

  @Test
  void tilesThatShareOneCornerChunkOverlap() throws Exception {
    assertEquals("AE8017 overlap", cause(load(List.of(tile(0, 0, 2, 2), tile(1, 1, 1, 1)))));
  }

  // The schema refuses these before any tile is read, though a later rule would refuse them too:
  // no tile has a height of 24, and none a negative tick.
  @Test
  void aHeightThatIsNoMultipleOfSixteenBreaksTheSchema() throws Exception {
    String manifest = TestManifests.store(site, List.of(tile(0, 0, 1, 1)), 24, 1);

    assertEquals(
        "AE8017 invalid_members",
        cause(new SnapshotStore(site).loadSnapshot(new DigestPrefix(manifest))));
  }

  @Test
  void aNegativeTickBreaksTheSchema() throws Exception {
    String manifest = TestManifests.store(site, List.of(tile(0, 0, 1, 1)), 16, -1);

    assertEquals(
        "AE8017 invalid_members",
        cause(new SnapshotStore(site).loadSnapshot(new DigestPrefix(manifest))));
  }
}
