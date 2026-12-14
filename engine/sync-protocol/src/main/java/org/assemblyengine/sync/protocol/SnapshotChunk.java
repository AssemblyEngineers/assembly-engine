package org.assemblyengine.sync.protocol;

import java.util.List;
import java.util.Optional;

/// One chunk of a snapshot. A chunk that is not `ok` holds no cells and no biomes, and its cells
/// are unknown, never air.
public sealed interface SnapshotChunk permits SnapshotChunk.Ok, SnapshotChunk.Missing {
  /// The chunk's position.
  ChunkPos chunk();

  /// A chunk read in full: the contents it holds and the runs of them that cover its cells, and the
  /// biomes of its cells when the snapshot has them.
  ///
  /// @param chunk the chunk's position
  /// @param palette each content the chunk holds once, in the order its cells first hold them; at
  ///   least one
  /// @param runData the runs that cover the chunk's cells in order: y from `min_y` up, and in each
  ///   layer z and then x ascending
  /// @param biomes the biomes of the chunk, or none for a chunk stored before biomes existed
  record Ok(ChunkPos chunk, List<Content> palette, SnapshotRuns runData, Optional<Biomes> biomes)
      implements SnapshotChunk {
    /// Refuses a palette that repeats a content, lists one no run uses or is used out of order; and
    /// runs that are empty, name no palette entry, count less than 1 or repeat the index before
    /// them. Whether the runs cover the chunk's cells depends on the snapshot's height, so
    /// [Snapshot] checks it.
    public Ok {
      palette = List.copyOf(palette);
      Rules.sizeBetween(palette, 1, Integer.MAX_VALUE, "/palette");
      Rules.distinct(palette, "/palette");
      Rules.runs(palette.size(), runData, "must list only contents that the runs use");
    }

    /// Copies the supplied run pairs into immutable storage.
    public Ok(ChunkPos chunk, List<Content> palette, List<Run> runs, Biomes biomes) {
      this(chunk, palette, SnapshotRuns.copyOf(runs), Optional.of(biomes));
    }

    /// The chunk's run pairs in cell order.
    public List<Run> runs() {
      return runData.asList();
    }

    /// A chunk with no biomes.
    public Ok(ChunkPos chunk, List<Content> palette, List<Run> runs) {
      this(chunk, palette, SnapshotRuns.copyOf(runs), Optional.empty());
    }
  }

  /// A chunk that holds no cells.
  ///
  /// @param chunk the chunk's position
  /// @param status why the chunk was not read
  record Missing(ChunkPos chunk, ChunkStatus status) implements SnapshotChunk {}

  /// A run of cells that hold one content, or of biome cells that hold one biome.
  ///
  /// @param paletteIndex the index in the palette of what the cells hold
  /// @param count the count of cells, at least 1
  record Run(int paletteIndex, long count) {}
}
