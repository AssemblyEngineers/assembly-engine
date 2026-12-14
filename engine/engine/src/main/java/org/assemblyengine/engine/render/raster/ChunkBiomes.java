package org.assemblyengine.engine.render.raster;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.jspecify.annotations.Nullable;

/// The biomes of the cells of one `ok` chunk, for the contents of its palette whose drawing a biome
/// decides. The biome of a cell is that of the 4 by 4 by 4 block of cells that holds it, and the
/// cell below the lowest layer has none. A chunk that holds no biomes, and a content that no biome
/// decides, need no lookup.
final class ChunkBiomes {
  private static final int CHUNK = 16;
  private static final int BLOCK = 4;
  private static final int LAYER_CELLS = CHUNK * CHUNK;
  private static final int NONE = -1;

  /// Works out the value of a content drawn in the colors of the biomes of its cell and the cell
  /// below it.
  @FunctionalInterface
  interface Values {
    /// The value of the content when its cell is in these biomes.
    int of(Content content, CellBiomes biomes);
  }

  private final Looks.Need[] need;
  private final List<String> names;
  private final @Nullable Biomes biomes;
  // The first biome cell of each run, or none for a chunk without biomes.
  private final long @Nullable [] starts;
  // The value of a (content, biome, below) already worked out, by their palette indices.
  private final Map<Long, Integer> memo = new LinkedHashMap<>();

  /// The biomes of a chunk whose palette is drawn by these looks.
  ChunkBiomes(SnapshotChunk.Ok chunk, Looks looks) {
    this.need = new Looks.Need[chunk.palette().size()];
    for (int i = 0; i < need.length; i++) {
      need[i] = looks.need(chunk.palette().get(i));
    }

    this.biomes = chunk.biomes().orElse(null);
    this.names = chunk.biomes().map(Biomes::palette).orElse(List.of());
    this.starts = biomes == null ? null : starts(biomes.runs());
  }

  /// The first biome cell of each run, from the lowest layer up.
  private static long[] starts(List<SnapshotChunk.Run> runs) {
    long[] starts = new long[runs.size()];
    long next = 0;
    for (int i = 0; i < starts.length; i++) {
      starts[i] = next;
      next += runs.get(i).count();
    }
    return starts;
  }

  /// Whether the drawing of the content at a palette index depends on the biome of its cell, which
  /// it does when its block takes a color from the biome and the chunk has biomes.
  boolean decides(int palette) {
    return biomes != null && need[palette] != Looks.Need.NONE;
  }

  /// The value of the content at a palette index in the cell at index `n` of the chunk, which runs
  /// from the lowest layer up and in each layer z and then x ascending.
  int value(int palette, long n, Content content, Values values) {
    if (biomes == null) {
      throw new IllegalStateException("a chunk without biomes decides no drawing");
    }

    long layer = n / LAYER_CELLS;
    int z = (int) (n >> 4 & (CHUNK - 1));
    int x = (int) (n & (CHUNK - 1));
    int own = biomeAt(block(layer, z, x));
    boolean lower = need[palette] == Looks.Need.OWN_AND_BELOW;
    int below = lower && layer > 0 ? biomeAt(block(layer - 1, z, x)) : NONE;

    long places = names.size() + 1L;
    long key = (palette * places + own + 1) * places + below + 1;
    Integer known = memo.get(key);
    if (known != null) {
      return known;
    }

    int value =
        values.of(
            content,
            new CellBiomes(
                Optional.of(names.get(own)),
                below == NONE ? Optional.empty() : Optional.of(names.get(below))));
    memo.put(key, value);
    return value;
  }

  /// The index of the biome cell that holds the cell in a layer at a z and x of the chunk.
  private static long block(long layer, int z, int x) {
    return (layer / BLOCK * BLOCK + z / BLOCK) * BLOCK + x / BLOCK;
  }

  /// The palette index for a biome cell, found among the compressed runs.
  private int biomeAt(long cell) {
    long[] runStarts = java.util.Objects.requireNonNull(starts);
    Biomes known = java.util.Objects.requireNonNull(biomes);
    int found = Arrays.binarySearch(runStarts, cell);
    int run = found >= 0 ? found : -found - 2;
    return known.runs().get(run).paletteIndex();
  }
}
