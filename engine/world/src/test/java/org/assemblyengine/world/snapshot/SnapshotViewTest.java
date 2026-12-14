package org.assemblyengine.world.snapshot;

import static org.assemblyengine.world.WorldData.AIR;
import static org.assemblyengine.world.WorldData.DIRT;
import static org.assemblyengine.world.WorldData.STONE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.WorldData;
import org.assemblyengine.world.WorldFault;
import org.junit.jupiter.api.Test;

/// Pins how a stored snapshot gives a cell its content: the order of the cells in a chunk, the run
/// a cell falls in, the chunks of a box that has negative coordinates, the tile of a tiled snapshot
/// that holds a cell, and the cells that are unknown rather than air.
class SnapshotViewTest {
  // The box is the chunks [-1, -1], [0, -1], [-1, 0] and [0, 0], in that order, 16 layers from y 0.
  // Chunk [-1, 0] holds air at its first cell, stone in the other 255 cells of its first layer,
  // dirt in the first cell of its second layer and air in the rest. Chunk [0, 0] is unsafe.
  private final SnapshotView view =
      new SnapshotView(
          WorldData.snapshot(
              -1,
              -1,
              2,
              2,
              List.of(
                  new SnapshotChunk.Ok(
                      new ChunkPos(-1, -1),
                      List.of(STONE),
                      List.of(new SnapshotChunk.Run(0, 4096))),
                  WorldData.air(0, -1, 16),
                  new SnapshotChunk.Ok(
                      new ChunkPos(-1, 0),
                      List.of(AIR, STONE, DIRT),
                      List.of(
                          new SnapshotChunk.Run(0, 1),
                          new SnapshotChunk.Run(1, 255),
                          new SnapshotChunk.Run(2, 1),
                          new SnapshotChunk.Run(0, 3839))),
                  WorldData.unsafe(0, 0))));

  private static Box box(long x1, long y1, long z1, long x2, long y2, long z2) {
    return new Box(new Position(x1, y1, z1), new Position(x2, y2, z2));
  }

  @Test
  void aCellHoldsTheContentOfTheRunItsIndexFallsIn() {
    // Index 0 is the first cell of the first run, and index 1 the first of the second.
    assertEquals(Optional.of(AIR), view.contentAt(new Position(-16, 0, 0)));
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-15, 0, 0)));

    // Index 255 is the last cell of the first layer: z 15 and x 15 of the chunk.
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-1, 0, 15)));

    // Index 256 is the first cell of the second layer, and 257 the second.
    assertEquals(Optional.of(DIRT), view.contentAt(new Position(-16, 1, 0)));
    assertEquals(Optional.of(AIR), view.contentAt(new Position(-15, 1, 0)));
  }

  @Test
  void aCellIsInTheLayerRowAndColumnItsCoordinatesNameWithinItsChunk() {
    // x moves along a row, z along the layer and y between layers, so these three cells are the
    // cells 1, 16 and 256 of the chunk: stone, stone, dirt.
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-15, 0, 0)));
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-16, 0, 1)));
    assertEquals(Optional.of(DIRT), view.contentAt(new Position(-16, 1, 0)));
    assertEquals(Optional.of(AIR), view.contentAt(new Position(-16, 0, 0)));
  }

  @Test
  void aCellWithANegativeCoordinateIsInTheChunkBelowZero() {
    // [-1, -1] is the first chunk of the snapshot and holds only stone; [0, -1] only air.
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-1, 15, -1)));
    assertEquals(Optional.of(STONE), view.contentAt(new Position(-16, 0, -16)));
    assertEquals(Optional.of(AIR), view.contentAt(new Position(0, 0, -1)));
  }

  @Test
  void aCellOfAChunkThatIsNotOkHasNoContent() {
    assertEquals(Optional.empty(), view.contentAt(new Position(0, 0, 0)));
    assertEquals(Optional.empty(), view.contentAt(new Position(15, 15, 15)));
  }

  @Test
  void aCellOutsideTheBoxOrTheHeightIsRefusedRatherThanReadFromAnotherChunk() {
    // x 16 is the column past the box, which an unchecked index would read from the next row.
    assertThrows(IllegalArgumentException.class, () -> view.contentAt(new Position(16, 0, -16)));
    assertThrows(IllegalArgumentException.class, () -> view.contentAt(new Position(-17, 0, 0)));
    assertThrows(IllegalArgumentException.class, () -> view.contentAt(new Position(0, 0, 16)));
    assertThrows(IllegalArgumentException.class, () -> view.contentAt(new Position(-16, 16, 0)));
    assertThrows(IllegalArgumentException.class, () -> view.contentAt(new Position(-16, -1, 0)));
  }

  @Test
  void knowsABoxExactlyWhenEveryCellOfItIsInAnOkChunkWithinTheBoxAndTheHeight() {
    assertTrue(view.knows(box(-16, 0, -16, -1, 15, -1)));
    assertTrue(view.knows(box(-16, 0, -16, 15, 15, -1)));
    assertTrue(view.knows(box(-16, 0, 0, -1, 15, 15)));

    // The unsafe chunk, by one cell on each axis.
    assertFalse(view.knows(box(-1, 0, 0, 0, 0, 0)));
    assertFalse(view.knows(box(-16, 0, -1, 0, 0, 0)));
    assertFalse(view.knows(box(0, 0, 0, 0, 0, 0)));
  }

  @Test
  void doesNotKnowACellBeyondTheBoxOrTheHeightOnAnyAxis() {
    assertFalse(view.knows(box(-17, 0, -16, -1, 0, -1)));
    assertFalse(view.knows(box(-16, 0, -17, -1, 0, -1)));
    assertFalse(view.knows(box(0, 0, -16, 16, 0, -1)));
    assertFalse(view.knows(box(-16, -1, -16, -1, 0, -1)));
    assertFalse(view.knows(box(-16, 0, -16, -1, 16, -1)));
    assertTrue(view.knows(box(-16, 15, -16, -1, 15, -1)));
    assertTrue(view.knows(box(-16, 0, -16, -1, 0, -1)));
  }

  @Test
  void aBoxThatIsWiderThanItIsDeepHasItsChunksInRowsOfItsWidth() {
    // Three chunks in x and two in z, so the chunk [2, 1] is the sixth in the order and the chunk
    // [0, 1] the fourth.
    var wide =
        new SnapshotView(
            WorldData.snapshot(
                0,
                0,
                3,
                2,
                List.of(
                    WorldData.air(0, 0, 16),
                    WorldData.air(1, 0, 16),
                    WorldData.air(2, 0, 16),
                    new SnapshotChunk.Ok(
                        new ChunkPos(0, 1), List.of(DIRT), List.of(new SnapshotChunk.Run(0, 4096))),
                    WorldData.air(1, 1, 16),
                    new SnapshotChunk.Ok(
                        new ChunkPos(2, 1),
                        List.of(STONE),
                        List.of(new SnapshotChunk.Run(0, 4096))))));

    assertEquals(Optional.of(STONE), wide.contentAt(new Position(47, 15, 31)));
    assertEquals(Optional.of(DIRT), wide.contentAt(new Position(0, 0, 16)));
    assertEquals(Optional.of(AIR), wide.contentAt(new Position(16, 0, 16)));
    assertEquals(Optional.of(AIR), wide.contentAt(new Position(47, 0, 15)));

    assertTrue(wide.knows(box(0, 0, 0, 47, 15, 31)));
    assertFalse(wide.knows(box(0, 0, 0, 48, 15, 31)));
    assertFalse(wide.knows(box(0, 0, 0, 47, 15, 32)));
  }

  // Three tiles in key order whose chunks, taken tile by tile, are not: the first tile is a column
  // of the chunks [0, 0] and [0, 1], and the second the chunk [1, 0]. The third, [3, 0], leaves the
  // chunk [2, 0] in no tile.
  private final SnapshotView tiled =
      new SnapshotView(
          new TiledSnapshot(
              "minecraft:overworld",
              0,
              0,
              16,
              List.of(
                  WorldData.snapshot(0, 0, 1, 2, List.of(filled(0, 0, STONE), filled(0, 1, DIRT))),
                  WorldData.snapshot(1, 0, 1, 1, List.of(filled(1, 0, DIRT))),
                  WorldData.snapshot(3, 0, 1, 1, List.of(WorldData.unsafe(3, 0))))));

  private static SnapshotChunk filled(int cx, int cz, Content content) {
    return new SnapshotChunk.Ok(
        new ChunkPos(cx, cz), List.of(content), List.of(new SnapshotChunk.Run(0, 4096)));
  }

  @Test
  void aCellOfATiledSnapshotHasTheContentOfTheTileThatHoldsItsChunk() {
    assertEquals(Optional.of(STONE), tiled.read(new Position(0, 0, 0)));
    assertEquals(Optional.of(DIRT), tiled.read(new Position(15, 15, 16)));
    assertEquals(Optional.of(DIRT), tiled.read(new Position(16, 0, 15)));
    assertEquals(Optional.of(DIRT), tiled.contentAt(new Position(31, 15, 0)));
  }

  @Test
  void aCellInNoTileOrInATileChunkThatIsNotOkHasNoContent() {
    // The chunk [2, 0] between the tiles, and [1, 1] beside the column.
    assertEquals(Optional.empty(), tiled.read(new Position(32, 0, 0)));
    assertEquals(Optional.empty(), tiled.read(new Position(16, 0, 16)));
    assertThrows(IllegalArgumentException.class, () -> tiled.contentAt(new Position(47, 0, 0)));
    assertThrows(IllegalArgumentException.class, () -> tiled.contentAt(new Position(0, 16, 0)));
    assertEquals(Optional.empty(), tiled.contentAt(new Position(48, 0, 0)));

    // A chunk past the range of a chunk coordinate is in no tile, though its x alone would make
    // the key of the chunk [0, 1], and its z alone that of [0, 0].
    assertEquals(Optional.empty(), tiled.read(new Position(16L << 32, 0, 0)));
    assertFalse(tiled.knows(box(16L << 32, 0, 0, 16L << 32, 0, 0)));
    assertEquals(Optional.empty(), tiled.read(new Position(0, 0, 16L << 32)));
  }

  @Test
  void knowsABoxAcrossTilesExactlyWhenEveryChunkOfItIsInATileAndOk() {
    assertTrue(tiled.knows(box(0, 0, 0, 31, 15, 15)));
    assertTrue(tiled.knows(box(0, 0, 0, 15, 15, 31)));
    assertFalse(tiled.knows(box(0, 0, 0, 31, 15, 16)));
    assertFalse(tiled.knows(box(16, 0, 0, 32, 0, 0)));
    assertFalse(tiled.knows(box(48, 0, 0, 48, 0, 0)));
    assertFalse(tiled.knows(box(0, 0, 0, 0, 16, 0)));
  }

  @Test
  void twoTilesThatHoldOneChunkAreAFaultOfTheReader() {
    var shared =
        new TiledSnapshot(
            "minecraft:overworld",
            0,
            0,
            16,
            List.of(
                WorldData.snapshot(0, 0, 1, 1, List.of(filled(0, 0, STONE))),
                WorldData.snapshot(0, 0, 1, 1, List.of(filled(0, 0, DIRT)))));

    WorldFault fault = assertThrows(WorldFault.class, () -> new SnapshotView(shared));
    assertEquals("tiles-share-no-chunk", fault.invariant());
  }

  @Test
  void aSnapshotThatStartsBelowZeroCountsLayersFromItsLowestY() {
    var low =
        new SnapshotView(
            new StoredSnapshot(
                "minecraft:overworld",
                0,
                -64,
                16,
                new Snapshot.Area(0, 0, 1, 1),
                List.of(
                    new SnapshotChunk.Ok(
                        new ChunkPos(0, 0),
                        List.of(STONE, DIRT),
                        List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 3840))))));

    assertEquals(Optional.of(STONE), low.contentAt(new Position(15, -64, 15)));
    assertEquals(Optional.of(DIRT), low.contentAt(new Position(0, -63, 0)));

    assertTrue(low.knows(box(0, -64, 0, 0, -49, 0)));
    assertFalse(low.knows(box(0, -65, 0, 0, -64, 0)));
    assertFalse(low.knows(box(0, -64, 0, 0, -48, 0)));
  }
}
