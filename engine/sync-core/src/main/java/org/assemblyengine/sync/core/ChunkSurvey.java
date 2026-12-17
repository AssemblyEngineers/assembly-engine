package org.assemblyengine.sync.core;

import java.util.Map;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.ChunkPos;

/// The chunk rules that a snapshot and a transaction share: a chunk is safe to read and write when
/// its saved record decodes and its eight neighbors are already at full status.
///
/// A survey asks the game what each chunk's record is once per `records` map, because boxes and
/// transactions share neighbors.
final class ChunkSurvey {
  private static final int NEIGHBOR_REACH = 1;

  private final GameAccess game;

  ChunkSurvey(GameAccess game) {
    this.game = game;
  }

  /// A chunk's record, asked of the game once per `records` map.
  ChunkRecord recordOf(String dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    ChunkRecord known = records.get(at);
    if (known == null) {
      known = game.recordOf(dimension, at);
      records.put(at, known);
    }
    return known;
  }

  /// Whether the chunk is `ok`: full, with eight full neighbors, and its cells and biomes decode.
  boolean isOk(String dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    return isStillSafe(dimension, at, records)
        && game.readChunk(dimension, at, cell -> {}, biome -> {});
  }

  /// Whether the chunk is full and its eight neighbors are full, which is all that can change for a
  /// chunk already known to decode.
  boolean isStillSafe(String dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    return recordOf(dimension, at, records) == ChunkRecord.FULL
        && neighborsAreFull(dimension, at, records);
  }

  /// Whether each of the eight chunks around this one is already at full status. A neighbor beyond
  /// the coordinates a chunk can have is not.
  boolean neighborsAreFull(String dimension, ChunkPos at, Map<ChunkPos, ChunkRecord> records) {
    for (int dz = -NEIGHBOR_REACH; dz <= NEIGHBOR_REACH; dz++) {
      for (int dx = -NEIGHBOR_REACH; dx <= NEIGHBOR_REACH; dx++) {
        boolean self = dx == 0 && dz == 0;
        if (!self && !isFull(dimension, at, dx, dz, records)) {
          return false;
        }
      }
    }
    return true;
  }

  /// Whether the chunk at an offset from this one is at full status, which no chunk past the edge
  /// of the coordinates is.
  private boolean isFull(
      String dimension, ChunkPos at, int dx, int dz, Map<ChunkPos, ChunkRecord> records) {
    long cx = (long) at.cx() + dx;
    long cz = (long) at.cz() + dz;
    int farthest = SnapshotReader.MAX_COORDINATE;
    if (Math.abs(cx) > farthest || Math.abs(cz) > farthest) {
      return false;
    }
    return recordOf(dimension, new ChunkPos((int) cx, (int) cz), records) == ChunkRecord.FULL;
  }
}
