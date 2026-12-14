package org.assemblyengine.world.snapshot;

import java.util.List;
import org.assemblyengine.sync.protocol.Snapshot;

/// A manifest and the tiles it lists, which the reader accepted together: each tile has the
/// manifest's dimension, `min_y` and height, no two tiles share a chunk, and the tick is the least
/// of theirs.
///
/// @param dimension the manifest's dimension
/// @param tick the manifest's tick, the least tick of its tiles
/// @param minY the manifest's `min_y`
/// @param height the manifest's height
/// @param tiles the stored snapshots the manifest lists, in its order, which is key order
public record TiledSnapshot(
    String dimension, long tick, long minY, long height, List<StoredSnapshot> tiles)
    implements SnapshotTiles {
  /// Copies the tiles, and refuses no tile, a tile whose dimension, `min_y` or height is not the
  /// manifest's, a tick that is not the least of the tiles', and a tile whose key comes before the
  /// key of the tile before it. Two tiles that share a chunk pass here: the reader of a manifest
  /// refuses them, and the view of the snapshot fails on them.
  ///
  /// @throws IllegalArgumentException when the tiles break one of those rules
  public TiledSnapshot {
    tiles = List.copyOf(tiles);
    if (tiles.isEmpty()) {
      throw new IllegalArgumentException("a tiled snapshot has at least one tile");
    }

    long least = Long.MAX_VALUE;
    for (int i = 0; i < tiles.size(); i++) {
      StoredSnapshot tile = tiles.get(i);
      if (!tile.dimension().equals(dimension) || tile.minY() != minY || tile.height() != height) {
        throw new IllegalArgumentException(
            "the tile of " + tile.box() + " has another dimension, min_y or height");
      }
      if (i > 0 && keyOrder(tile.box(), tiles.get(i - 1).box()) < 0) {
        throw new IllegalArgumentException("the tile of " + tile.box() + " is out of key order");
      }
      least = Math.min(least, tile.tick());
    }
    if (least != tick) {
      throw new IllegalArgumentException("the tick " + tick + " is not the least of the tiles'");
    }
  }

  /// Compares two boxes by their keys: ascending cz, then ascending cx.
  private static int keyOrder(Snapshot.Area a, Snapshot.Area b) {
    int byZ = Integer.compare(a.cz(), b.cz());
    return byZ != 0 ? byZ : Integer.compare(a.cx(), b.cx());
  }
}
