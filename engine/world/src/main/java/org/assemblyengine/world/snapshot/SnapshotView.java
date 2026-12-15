package org.assemblyengine.world.snapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Optional;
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

  private final SnapshotTiles snapshot;
  // The key of every chunk of the tiles, ascending, so a chunk is found by a binary search whatever
  // the tiles' boxes are. Keys order by cz and then cx, the order of the chunks of one stored
  // snapshot, so a snapshot of one tile needs no sorting.
  private final long[] keys;
  private final SnapshotChunk[] chunks;
  // For each chunk in key order, the index of the first cell of each of its runs; empty for a chunk
  // that is not `ok`. The cells of a chunk run from the lowest layer up, and within a layer by z
  // and then x.
  private final long[][] runStarts;
  // The same for the runs of each chunk's biomes, over biome cells; empty for a chunk with none.
  private final long[][] biomeStarts;

  /// A view of the snapshot's tiles, with the first cell of each run worked out once.
  ///
  /// @throws WorldFault when two tiles hold one chunk, which the reader of a manifest refuses
  public SnapshotView(SnapshotTiles snapshot) {
    this.snapshot = snapshot;

    var all = new ArrayList<SnapshotChunk>();
    for (StoredSnapshot tile : snapshot.tiles()) {
      all.addAll(tile.chunks());
    }
    if (snapshot.tiles().size() > 1) {
      all.sort(Comparator.comparingLong(chunk -> key(chunk.chunk().cx(), chunk.chunk().cz())));
    }

    this.keys = new long[all.size()];
    this.chunks = all.toArray(new SnapshotChunk[0]);
    this.runStarts = new long[all.size()][];
    this.biomeStarts = new long[all.size()][];
    for (int i = 0; i < chunks.length; i++) {
      keys[i] = key(chunks[i].chunk().cx(), chunks[i].chunk().cz());
      if (i > 0 && keys[i] == keys[i - 1]) {
        throw new WorldFault("tiles-share-no-chunk", chunks[i].chunk() + " is in two tiles");
      }
      runStarts[i] = chunks[i] instanceof SnapshotChunk.Ok ok ? starts(ok.runData()) : new long[0];
      biomeStarts[i] =
          chunks[i] instanceof SnapshotChunk.Ok ok && ok.biomes().isPresent()
              ? starts(ok.biomes().orElseThrow().runData())
              : new long[0];
    }
  }

  /// A chunk's key: cz in the high half, and cx moved to start at zero in the low half, so that
  /// keys order by cz and then cx.
  private static long key(long cx, long cz) {
    return (cz << Integer.SIZE) | (cx - Integer.MIN_VALUE);
  }

  /// The index of the first cell of each of the runs.
  private static long[] starts(SnapshotRuns runs) {
    long[] starts = new long[runs.size()];
    long next = 0;

    for (int i = 0; i < starts.length; i++) {
      starts[i] = next;
      next = Math.addExact(next, runs.count(i));
    }

    return starts;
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
    long z = Math.floorMod(at.z(), Coordinates.CHUNK_SIZE) / BIOME_SIDE;
    long x = Math.floorMod(at.x(), Coordinates.CHUNK_SIZE) / BIOME_SIDE;
    long cell = (layer * BIOME_SIDE + z) * BIOME_SIDE + x;

    int found = Arrays.binarySearch(biomeStarts[chunk], cell);
    // A biome cell inside a run is not a run's first, so the search returns the place after it.
    int run = found >= 0 ? found : -found - 2;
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
    long z = Math.floorMod(at.z(), Coordinates.CHUNK_SIZE);
    long x = Math.floorMod(at.x(), Coordinates.CHUNK_SIZE);
    long cell = (layer * Coordinates.CHUNK_SIZE + z) * Coordinates.CHUNK_SIZE + x;

    int found = Arrays.binarySearch(runStarts[chunk], cell);
    // A cell inside a run is not a run's first cell, so the search returns the place after the run
    // that holds it.
    int run = found >= 0 ? found : -found - 2;

    return Optional.of(ok.palette().get(ok.runData().paletteIndex(run)));
  }
}
