package org.assemblyengine.world.snapshot;

import static org.assemblyengine.world.WorldData.unsafe;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;

/// Pins what a tiled snapshot refuses: no tile, a tile whose dimension, `min_y` or height is not
/// the manifest's, a tick that is not the least of the tiles', and tiles out of key order.
class TiledSnapshotTest {
  private static final String OVERWORLD = "minecraft:overworld";

  // A one-chunk tile at the chunk, 16 layers from y 0, read at the tick.
  private static StoredSnapshot tile(int cx, int cz, long tick) {
    return tile(OVERWORLD, cx, cz, tick, 0, 16);
  }

  private static StoredSnapshot tile(
      String dimension, int cx, int cz, long tick, long minY, long height) {
    return new StoredSnapshot(
        dimension, tick, minY, height, new Snapshot.Area(cx, cz, 1, 1), List.of(unsafe(cx, cz)));
  }

  private static TiledSnapshot tiled(long tick, StoredSnapshot... tiles) {
    return new TiledSnapshot(OVERWORLD, tick, 0, 16, List.of(tiles));
  }

  @Test
  void acceptsTilesInKeyOrderWithTheLeastTick() {
    assertDoesNotThrow(() -> tiled(3, tile(5, 0, 7), tile(0, 1, 3), tile(1, 1, 9)));
  }

  @Test
  void refusesNoTile() {
    assertThrows(IllegalArgumentException.class, () -> tiled(0));
    // The greatest tick is the least tick of no tile, so only the count refuses this one.
    assertThrows(IllegalArgumentException.class, () -> tiled(Long.MAX_VALUE));
  }

  @Test
  void refusesATileWithAnotherDimensionMinYOrHeight() {
    assertThrows(
        IllegalArgumentException.class,
        () -> tiled(0, tile(0, 0, 0), tile("minecraft:the_nether", 1, 0, 0, 0, 16)));
    assertThrows(
        IllegalArgumentException.class,
        () -> tiled(0, tile(0, 0, 0), tile(OVERWORLD, 1, 0, 0, -16, 16)));
    assertThrows(
        IllegalArgumentException.class,
        () -> tiled(0, tile(0, 0, 0), tile(OVERWORLD, 1, 0, 0, 0, 32)));
  }

  @Test
  void refusesATickThatIsNotTheLeastOfTheTiles() {
    assertThrows(IllegalArgumentException.class, () -> tiled(7, tile(0, 0, 7), tile(1, 0, 3)));
    assertThrows(IllegalArgumentException.class, () -> tiled(2, tile(0, 0, 7), tile(1, 0, 3)));
  }

  @Test
  void refusesATileWhoseKeyComesBeforeTheKeyBeforeIt() {
    // By cx within one cz, and by cz whatever the cx.
    assertThrows(IllegalArgumentException.class, () -> tiled(0, tile(1, 0, 0), tile(0, 0, 0)));
    assertThrows(IllegalArgumentException.class, () -> tiled(0, tile(0, 1, 0), tile(5, 0, 0)));
    // A third key after the first but before the second: each key is held to the one before it,
    // not to the first.
    assertThrows(
        IllegalArgumentException.class,
        () -> tiled(0, tile(0, 0, 0), tile(2, 0, 0), tile(1, 0, 0)));
  }
}
