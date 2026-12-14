package org.assemblyengine.sync.protocol;

import java.util.List;

/// The biomes of a chunk. The game keeps one biome for each block of 4 by 4 by 4 cells, and this is
/// the same two-array encoding as the chunk's cells, at that resolution: a palette of biome ids and
/// runs of a palette index and a count over the biome cells from the lowest layer up, in each layer
/// z and then x ascending.
///
/// @param palette each biome id the chunk holds once, in the order its biome cells first hold them;
///   at least one
/// @param runData the runs that cover the chunk's biome cells in order
public record Biomes(List<String> palette, SnapshotRuns runData) {
  private static final long CELLS_PER_BIOME_COLUMN = 4;

  /// Refuses a palette that is empty, holds an id that is not a resource location or repeats one;
  /// and runs that are empty, name no palette entry, use an entry out of order, count less than 1,
  /// repeat the index before them or leave a palette entry unused. Whether the runs cover the
  /// chunk's biome cells depends on the snapshot's height, so [Snapshot] checks it.
  public Biomes {
    palette = List.copyOf(palette);
    Rules.sizeBetween(palette, 1, Integer.MAX_VALUE, "/palette");
    for (int i = 0; i < palette.size(); i++) {
      Rules.resourceId(palette.get(i), "/palette/" + i);
    }
    Rules.distinct(palette, "/palette");
    Rules.runs(palette.size(), runData, "must list only biomes that the runs use");
  }

  /// Copies the supplied biome run pairs into immutable storage.
  public Biomes(List<String> palette, List<SnapshotChunk.Run> runs) {
    this(palette, SnapshotRuns.copyOf(runs));
  }

  /// The biome run pairs in cell order.
  public List<SnapshotChunk.Run> runs() {
    return runData.asList();
  }

  /// The count of biome cells of a chunk of a height: a grid of 4 by 4 columns, each as tall as the
  /// height has groups of 4 layers, so four times the height.
  static long cellsOf(long height) {
    return CELLS_PER_BIOME_COLUMN * height;
  }
}
