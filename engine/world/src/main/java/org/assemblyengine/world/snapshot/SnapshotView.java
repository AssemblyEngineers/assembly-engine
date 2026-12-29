package org.assemblyengine.world.snapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Biomes;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.SnapshotRuns;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.WorldFault;

/// Looks up the content a snapshot gives a cell, whichever of its tiles holds the cell's chunk. A
/// cell in no tile, outside the snapshot's height, or in a chunk that is not `ok`, has no content:
/// it is unknown, never air.
public final class SnapshotView {
  // The cells along an edge of the block of cells that has one biome.
  private static final int BIOME_SIDE = 4;
  private static final int BIOMES_PER_SIDE = Coordinates.CHUNK_SIZE / BIOME_SIDE;
  private static final int CELLS_PER_LAYER = Coordinates.CHUNK_SIZE * Coordinates.CHUNK_SIZE;
  private static final int BIOMES_PER_LAYER = BIOMES_PER_SIDE * BIOMES_PER_SIDE;

  private final SnapshotTiles snapshot;
  // The key of every chunk of the tiles, ascending, so a chunk is found by a binary search whatever
  // the tiles' boxes are. Keys order by cz and then cx, the order of the chunks of one stored
  // snapshot, so a snapshot of one tile needs no sorting.
  private final long[] keys;
  private final SnapshotChunk[] chunks;
  private final RunIndex runStarts;
  private final RunIndex biomeStarts;

  /// A view of the snapshot's tiles, with the first cell of each run worked out once.
  ///
  /// @throws WorldFault when two tiles hold one chunk, which the reader of a manifest refuses
  public SnapshotView(SnapshotTiles snapshot) {
    this(snapshot, () -> {});
  }

  /// Builds a view for a probe that may be canceled while sorting chunks or indexing runs. Clears
  /// the interrupt status when it throws [InterruptedException].
  ///
  /// @throws InterruptedException when the current thread is interrupted while building the view
  /// @throws WorldFault when two tiles hold one chunk, which the reader of a manifest refuses
  public static SnapshotView interruptibly(SnapshotTiles snapshot) throws InterruptedException {
    try {
      return new SnapshotView(snapshot, SnapshotView::checkInterrupted);
    } catch (CancellationException _) {
      throw new InterruptedException();
    }
  }

  /// Populates both indexes before publishing the view so lookups need no synchronization.
  private SnapshotView(SnapshotTiles snapshot, Runnable checkpoint) {
    checkpoint.run();
    this.snapshot = snapshot;
    this.chunks = orderedChunks(snapshot.tiles(), checkpoint).toArray(new SnapshotChunk[0]);
    checkpoint.run();
    this.keys = new long[chunks.length];
    this.runStarts = new RunIndex(chunks.length, snapshot.height(), CELLS_PER_LAYER);
    this.biomeStarts =
        new RunIndex(chunks.length, snapshot.height() / BIOME_SIDE, BIOMES_PER_LAYER);
    for (int i = 0; i < chunks.length; i++) {
      checkpoint.run();
      SnapshotChunk chunk = chunks[i];
      keys[i] = key(chunk);
      if (i > 0 && keys[i] == keys[i - 1]) {
        throw new WorldFault("tiles-share-no-chunk", chunk.chunk() + " is in two tiles");
      }
      if (chunk instanceof SnapshotChunk.Ok ok) {
        runStarts.add(i, ok.runData(), checkpoint);
        if (ok.biomes().isPresent()) {
          biomeStarts.add(i, ok.biomes().orElseThrow().runData(), checkpoint);
        }
      }
    }
    checkpoint.run();
  }

  /// Each tile is already sorted, but its chunks may interleave with those of its neighbors.
  private static List<SnapshotChunk> orderedChunks(
      List<StoredSnapshot> tiles, Runnable checkpoint) {
    if (tiles.size() == 1) {
      return tiles.getFirst().chunks();
    }
    var all = new ArrayList<SnapshotChunk>();
    for (StoredSnapshot tile : tiles) {
      checkpoint.run();
      all.addAll(tile.chunks());
    }
    all.sort((first, second) -> {
      checkpoint.run();
      return Long.compare(key(first), key(second));
    });
    checkpoint.run();
    return all;
  }

  /// Unwinds through the sort comparator, which cannot throw a checked exception. The factory
  /// translates this signal into a checked interruption.
  private static void checkInterrupted() {
    if (Thread.interrupted()) {
      throw new CancellationException();
    }
  }

  private static long key(SnapshotChunk chunk) {
    return key(chunk.chunk().cx(), chunk.chunk().cz());
  }

  /// A chunk's key: cz in the high half, and cx moved to start at zero in the low half, so that
  /// keys order by cz and then cx.
  private static long key(long cx, long cz) {
    return (cz << Integer.SIZE) | (cx - Integer.MIN_VALUE);
  }

  /// The id of the dimension the snapshot's cells are in.
  public String dimension() {
    return snapshot.dimension();
  }

  /// The tick of the captured cells.
  public long tick() {
    return snapshot.tick();
  }

  /// The y of the snapshot's lowest layer of cells.
  public long floorY() {
    return snapshot.minY();
  }

  /// The content of a cell, or none when the cell is unknown: in no tile, outside the snapshot's
  /// height, or in a chunk that is not `ok`.
  public Optional<Content> read(Position at) {
    int chunk = chunkOf(at);
    return chunk < 0 || !withinHeight(at.y(), at.y()) ? Optional.empty() : content(chunk, at);
  }

  /// Tests the closed column from the snapshot floor through the given cell. Unknown cells fail the
  /// test. A run that spans several layers gives the same content at each visit.
  public boolean matchesColumnToFloor(Position top, Predicate<Content> matches) {
    int chunk = chunkOf(top);
    if (chunk < 0
        || !withinHeight(top.y(), top.y())
        || !(chunks[chunk] instanceof SnapshotChunk.Ok ok)) {
      return false;
    }
    int z = Math.floorMod(top.z(), Coordinates.CHUNK_SIZE);
    int x = Math.floorMod(top.x(), Coordinates.CHUNK_SIZE);
    int cell = z * Coordinates.CHUNK_SIZE + x;
    long layer = top.y() - snapshot.minY();
    while (layer >= 0) {
      int run = runStarts.find(chunk, layer, cell);
      if (!matches.test(ok.palette().get(ok.runData().paletteIndex(run)))) return false;
      layer = runStarts.firstLayer(chunk, run, cell) - 1;
    }
    return true;
  }

  /// The biome of a cell, which is the biome of the 4 by 4 by 4 biome cell that holds it, or none
  /// when the cell is unknown or its chunk holds no biomes: in no tile, outside the snapshot's
  /// height, in a chunk that is not `ok`, or in a chunk stored before biomes were dumped.
  public Optional<String> biomeAt(Position at) {
    int chunk = chunkOf(at);
    if (chunk < 0 || !withinHeight(at.y(), at.y())) {
      return Optional.empty();
    }
    if (!(chunks[chunk] instanceof SnapshotChunk.Ok ok) || ok.biomes().isEmpty()) {
      return Optional.empty();
    }

    Biomes biomes = ok.biomes().orElseThrow();
    long layer = (at.y() - snapshot.minY()) / BIOME_SIDE;
    int z = Math.floorMod(at.z(), Coordinates.CHUNK_SIZE) / BIOME_SIDE;
    int x = Math.floorMod(at.x(), Coordinates.CHUNK_SIZE) / BIOME_SIDE;
    int run = biomeStarts.find(chunk, layer, z * BIOMES_PER_SIDE + x);
    return Optional.of(biomes.palette().get(biomes.runData().paletteIndex(run)));
  }

  /// Whether the snapshot gives content to every cell of the box.
  public boolean knows(Box box) {
    if (!withinHeight(box.min().y(), box.max().y())) {
      return false;
    }

    for (long cz = Math.floorDiv(box.min().z(), Coordinates.CHUNK_SIZE);
        cz <= Math.floorDiv(box.max().z(), Coordinates.CHUNK_SIZE);
        cz++) {
      for (long cx = Math.floorDiv(box.min().x(), Coordinates.CHUNK_SIZE);
          cx <= Math.floorDiv(box.max().x(), Coordinates.CHUNK_SIZE);
          cx++) {
        int at = chunkIndex(cx, cz);
        if (at < 0 || !(chunks[at] instanceof SnapshotChunk.Ok)) {
          return false;
        }
      }
    }

    return true;
  }

  /// The content of a cell in a tile and inside the snapshot's height, or none when its chunk is
  /// not `ok`.
  ///
  /// @throws IllegalArgumentException when the cell is in no tile or outside the snapshot's height
  public Optional<Content> contentAt(Position at) {
    int chunk = chunkOf(at);
    if (chunk < 0 || !withinHeight(at.y(), at.y())) {
      throw new IllegalArgumentException(at + " is in no tile or outside the snapshot's height");
    }
    return content(chunk, at);
  }

  /// Compare the highest cell's layer rather than forming a top coordinate that may overflow. For
  /// an ordered interval starting at or above the floor, a negative layer can only result from a
  /// distance greater than Long.MAX_VALUE, outside any snapshot height.
  private boolean withinHeight(long lowest, long highest) {
    long floor = snapshot.minY();
    long highestLayer = highest - floor;
    return lowest >= floor && highestLayer >= 0 && highestLayer < snapshot.height();
  }

  /// The index of the chunk that holds a cell, or a negative number when no tile holds it.
  private int chunkOf(Position at) {
    return chunkIndex(
        Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE),
        Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE));
  }

  /// The index of a chunk among the tiles' chunks, or a negative number when no tile holds it.
  private int chunkIndex(long cx, long cz) {
    // A chunk coordinate past the range of an int is in no tile, and its key could stand for
    // another chunk's.
    if (cx != (int) cx || cz != (int) cz) {
      return -1;
    }
    return Arrays.binarySearch(keys, key(cx, cz));
  }

  /// The content of a cell of a chunk the view holds, or none when the chunk is not `ok`.
  private Optional<Content> content(int chunk, Position at) {
    if (!(chunks[chunk] instanceof SnapshotChunk.Ok ok)) {
      return Optional.empty();
    }

    long layer = at.y() - snapshot.minY();
    int z = Math.floorMod(at.z(), Coordinates.CHUNK_SIZE);
    int x = Math.floorMod(at.x(), Coordinates.CHUNK_SIZE);
    int run = runStarts.find(chunk, layer, z * Coordinates.CHUNK_SIZE + x);

    return Optional.of(ok.palette().get(ok.runData().paletteIndex(run)));
  }

  /// Starts of the runs in each indexed chunk, in layer, row, column order. A narrow index keeps
  /// one flat offset per run. A wide index keeps the layer and one unsigned byte for the cell
  /// within it, so even the largest permitted height can be searched without multiplying a layer by
  /// the stride. No arrays escape construction or lookup.
  private static final class RunIndex {
    private static final byte[][] NO_WIDE_STARTS = new byte[0][];
    private static final int RUN_CHECK_INTERVAL = 1024;

    private final int cellsPerLayer;
    private final long[][] starts;
    private final byte[][] cellsWithinLayers;

    /// Chooses the representation by checking whether the last cell of the last layer fits a signed
    /// offset, without forming that offset or the exclusive end.
    private RunIndex(int chunks, long layers, int cellsPerLayer) {
      this.cellsPerLayer = cellsPerLayer;
      this.starts = new long[chunks][];
      long lastNarrowLayer = (Long.MAX_VALUE - (cellsPerLayer - 1)) / cellsPerLayer;
      this.cellsWithinLayers = layers - 1 <= lastNarrowLayer ? NO_WIDE_STARTS : new byte[chunks][];
    }

    /// Stores starts only for chunks with runs, in the representation used by lookups.
    private void add(int chunk, SnapshotRuns runs, Runnable checkpoint) {
      checkpoint.run();
      long[] chunkStarts = new long[runs.size()];
      starts[chunk] = chunkStarts;
      if (cellsWithinLayers.length == 0) {
        indexOffsets(runs, chunkStarts, checkpoint);
      } else {
        byte[] cells = new byte[runs.size()];
        cellsWithinLayers[chunk] = cells;
        indexLayers(runs, chunkStarts, cells, checkpoint);
      }
    }

    /// Stops at the last run start, which fits even when the sum of all counts would overflow.
    private static void indexOffsets(SnapshotRuns runs, long[] offsets, Runnable checkpoint) {
      long offset = 0;
      for (int i = 1; i < offsets.length; i++) {
        checkRun(i, checkpoint);
        offset = Math.addExact(offset, runs.count(i - 1));
        offsets[i] = offset;
      }
    }

    /// Uses the quotient and remainder of each count so every indexed layer stays within the
    /// validated height and every cell stays within its layer.
    private void indexLayers(SnapshotRuns runs, long[] layers, byte[] cells, Runnable checkpoint) {
      long layer = 0;
      int cell = 0;
      for (int i = 1; i < layers.length; i++) {
        checkRun(i, checkpoint);
        long count = runs.count(i - 1);
        cell += (int) (count % cellsPerLayer);
        layer = Math.addExact(layer, count / cellsPerLayer + cell / cellsPerLayer);
        cell %= cellsPerLayer;
        layers[i] = layer;
        cells[i] = (byte) cell;
      }
    }

    /// Bounds cancellation latency in a chunk with many runs without polling on every addition.
    private static void checkRun(int run, Runnable checkpoint) {
      if (run % RUN_CHECK_INTERVAL == 0) {
        checkpoint.run();
      }
    }

    /// Returns the run covering a cell already known to be within the indexed chunk's bounds.
    private int find(int chunk, long layer, int cell) {
      long[] chunkStarts = starts[chunk];
      if (cellsWithinLayers.length == 0) {
        int found = Arrays.binarySearch(chunkStarts, layer * cellsPerLayer + cell);
        return found >= 0 ? found : -found - 2;
      }
      return findWide(chunkStarts, cellsWithinLayers[chunk], layer, cell);
    }

    /// The first visit to this column in the run. A start later in the row order skips the column
    /// in its first layer.
    private long firstLayer(int chunk, int run, int cell) {
      long start = starts[chunk][run];
      if (cellsWithinLayers.length == 0) {
        return start / cellsPerLayer + (start % cellsPerLayer > cell ? 1 : 0);
      }
      return start + (Byte.toUnsignedInt(cellsWithinLayers[chunk][run]) > cell ? 1 : 0);
    }

    /// Find the last start at or before the target by searching for its successor.
    private static int findWide(long[] layers, byte[] cells, long layer, int cell) {
      int low = 0;
      int high = layers.length;
      while (low < high) {
        int mid = (low + high) >>> 1;
        if (layers[mid] < layer
            || (layers[mid] == layer && Byte.toUnsignedInt(cells[mid]) <= cell)) {
          low = mid + 1;
        } else {
          high = mid;
        }
      }
      return low - 1;
    }
  }
}
