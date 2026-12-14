package org.assemblyengine.world.snapshot;

import java.util.List;

/// A snapshot as a command reads it: the dimension, the tick, the layers of cells from `minY`, and
/// the stored snapshots that hold its chunks, its tiles. A stored snapshot is the one tile of
/// itself, and a tiled snapshot takes the other members from its manifest. No chunk is in two
/// tiles, and a chunk in no tile gives its cells no content, as a chunk outside one stored
/// snapshot's box does.
public sealed interface SnapshotTiles permits StoredSnapshot, TiledSnapshot {
  /// The dimension's resource location.
  String dimension();

  /// The tick the comparison with an apply's finishing tick reads: for a tiled snapshot, the least
  /// tick of its tiles.
  long tick();

  /// The lowest y of the dimension.
  long minY();

  /// The count of y layers, a multiple of 16.
  long height();

  /// The tiles, in key order: ascending by the cz and then the cx of their boxes.
  List<StoredSnapshot> tiles();
}
