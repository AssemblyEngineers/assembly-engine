package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.Test;

/// Pins compressed biome lookup and cropped scenes of tall stored snapshots.
class ChunkBiomesTest {
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final Content GRASS = new Content.Plain("minecraft:grass_block", Map.of());
  private static final String PLAINS = "minecraft:plains";
  private static final String SWAMP = "minecraft:swamp";
  private static final long TALL = 536_870_912L;
  private static final long MAX_INDEXED_HEIGHT = Long.MAX_VALUE / 4096 * 16;

  @Test
  void acceptedTallSnapshotsBuildCroppedScenesForPlainAndTintedContent() {
    for (long height : new long[] {TALL, MAX_INDEXED_HEIGHT}) {
      for (boolean withBiomes : new boolean[] {false, true}) {
        for (Content content : List.of(STONE, GRASS)) {
          var chunk = chunk(content, height, withBiomes);
          var snapshot =
              new Snapshot(
                  "minecraft:overworld",
                  0,
                  0,
                  height,
                  new Snapshot.Area(0, 0, 1, 1),
                  List.of(chunk));
          byte[] bytes = snapshot.toBytes();
          var accepted =
              assertInstanceOf(
                  Reading.Accepted.class,
                  StoreReader.readSnapshot(StoreReader.digest(bytes) + ".json", bytes));
          var stored = ((SnapshotLoad) accepted.value()).snapshot();

          for (long y : new long[] {0, height - 1}) {
            var frame = new Frame(new Position(8, y, 8), new Position(8, y, 8));
            Scene scene =
                Scene.build(
                    frame, stored, List.of(), List.of(), List.of(), ImageKind.BEFORE, looks());
            int value =
                scene.cells()[(scene.sizeY() - 1) * scene.sizeZ() * scene.sizeX() + 8 * 17 + 8];
            boolean tinted = withBiomes && content.equals(GRASS);
            assertEquals(tinted, scene.drawing(value).fallback(), height + " " + y + " " + content);
          }
        }
      }
    }
  }

  @Test
  void compressedRunsSelectOwnAndBelowAcrossBoundariesAndMemoize() {
    var biomes =
        new Biomes(
            List.of(PLAINS, SWAMP),
            List.of(
                new SnapshotChunk.Run(0, 16),
                new SnapshotChunk.Run(1, 1),
                new SnapshotChunk.Run(0, 4 * TALL - 17)));
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0),
            List.of(GRASS),
            List.of(new SnapshotChunk.Run(0, 256 * TALL)),
            biomes);
    var colored = new ChunkBiomes(chunk, looks());
    var seen = new ArrayList<CellBiomes>();
    ChunkBiomes.Values record =
        (content, pair) -> {
          seen.add(pair);
          return seen.size();
        };

    assertTrue(colored.decides(0));
    assertEquals(1, colored.value(0, 0, GRASS, record));
    assertEquals(2, colored.value(0, 4 * 256, GRASS, record));
    assertEquals(3, colored.value(0, 4 * 256 + 4, GRASS, record));
    assertEquals(4, colored.value(0, 5 * 256, GRASS, record));
    assertEquals(3, colored.value(0, (TALL - 1) * 256, GRASS, record));
    assertEquals(
        List.of(
            new CellBiomes(Optional.of(PLAINS), Optional.empty()),
            new CellBiomes(Optional.of(SWAMP), Optional.of(PLAINS)),
            new CellBiomes(Optional.of(PLAINS), Optional.of(PLAINS)),
            new CellBiomes(Optional.of(SWAMP), Optional.of(SWAMP))),
        seen);
  }

  @Test
  void missingBiomesAndPlainContentNeedNoLookup() {
    assertFalse(new ChunkBiomes(chunk(GRASS, 16, false), looks()).decides(0));
    assertFalse(new ChunkBiomes(chunk(STONE, 16, true), looks()).decides(0));
  }

  private static SnapshotChunk.Ok chunk(Content content, long height, boolean withBiomes) {
    var biomes = new Biomes(List.of(PLAINS), List.of(new SnapshotChunk.Run(0, 4 * height)));
    var pos = new ChunkPos(0, 0);
    var palette = List.of(content);
    var runs = List.of(new SnapshotChunk.Run(0, 256 * height));
    return withBiomes
        ? new SnapshotChunk.Ok(pos, palette, runs, biomes)
        : new SnapshotChunk.Ok(pos, palette, runs);
  }

  private static Looks looks() {
    return new Looks() {
      @Override
      public Need need(Content content) {
        return content.equals(GRASS) ? Need.OWN_AND_BELOW : Need.NONE;
      }

      @Override
      public Drawing of(Content content, CellBiomes biomes) {
        return new Drawing(List.of(), biomes.own().isPresent());
      }
    };
  }
}
