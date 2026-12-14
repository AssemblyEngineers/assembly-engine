package org.assemblyengine.sync.core;

import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;

/// Which chunks a transaction's cells lie in and which an entity could reach them from. A chunk is
/// 16 cells wide in x and z.
final class Chunks {
  /// The order the wire format lists chunks in: by cz and then by cx.
  static final Comparator<ChunkPos> BY_Z_THEN_X =
      Comparator.comparingInt(ChunkPos::cz).thenComparingInt(ChunkPos::cx);

  private static final long CHUNK_WIDTH = 16;

  private Chunks() {}

  /// The chunk a cell lies in. The cell MUST be [#isInRange] in x and z.
  static ChunkPos of(Position at) {
    return new ChunkPos(
        Math.toIntExact(Math.floorDiv(at.x(), CHUNK_WIDTH)),
        Math.toIntExact(Math.floorDiv(at.z(), CHUNK_WIDTH)));
  }

  /// Whether a block coordinate lies in a chunk whose coordinate a [ChunkPos] allows.
  static boolean isInRange(long blockCoordinate) {
    return isChunkInRange(Math.floorDiv(blockCoordinate, CHUNK_WIDTH));
  }

  private static boolean isChunkInRange(long chunkCoordinate) {
    return Math.abs(chunkCoordinate) <= SnapshotReader.MAX_COORDINATE;
  }

  /// The chunks a unit's cells lie in, each once, in the order the unit first names them.
  static Set<ChunkPos> ofUnit(List<Cell> unit) {
    var chunks = new LinkedHashSet<ChunkPos>();
    for (Cell cell : unit) {
      chunks.add(of(cell.at()));
    }
    return chunks;
  }

  /// The reach of a unit: the chunks within the range of a [ChunkPos] that hold a column whose x
  /// and z each differ by at most 8 from a cell's, each once. A cell's columns span 17 along x and
  /// along z, so they lie in two chunks along each, the lower of which [#reachCorner] names. The
  /// chunks are in the order the unit first reaches them, each cell's by cz and then by cx. Every
  /// cell MUST be [#isInRange] in x and z.
  static Set<ChunkPos> reachOfUnit(List<Cell> unit) {
    var reach = new LinkedHashSet<ChunkPos>();
    for (Column chunk : reachColumns(unit)) {
      reach.add(new ChunkPos(Math.toIntExact(chunk.cx()), Math.toIntExact(chunk.cz())));
    }
    return reach;
  }

  /// How many chunks a unit's reach holds. Unlike [#reachOfUnit], a cell need not be [#isInRange],
  /// so it counts a unit that has not been checked against the dimension yet.
  static int countReachOfUnit(List<Cell> unit) {
    return reachColumns(unit).size();
  }

  /// The reach of a unit, as [#reachOfUnit] orders it, in coordinates that need no range check.
  /// Cells that share the lower chunk along both axes share their reach, so each such pair is
  /// expanded once.
  private static Set<Column> reachColumns(List<Cell> unit) {
    var corners = new LinkedHashSet<Column>();
    for (Cell cell : unit) {
      corners.add(reachCorner(cell.at()));
    }
    var reach = new LinkedHashSet<Column>();
    for (Column corner : corners) {
      for (long cz = corner.cz(); cz <= corner.cz() + 1; cz++) {
        for (long cx = corner.cx(); cx <= corner.cx() + 1; cx++) {
          if (isChunkInRange(cx) && isChunkInRange(cz)) {
            reach.add(new Column(cx, cz));
          }
        }
      }
    }
    return reach;
  }

  /// The lower chunk along x and along z of the two a cell's reach lies in, which is the chunk of
  /// the column 8 below the cell's, found without the subtraction so no coordinate overflows.
  private static Column reachCorner(Position at) {
    return new Column(lowerReach(at.x()), lowerReach(at.z()));
  }

  private static long lowerReach(long blockCoordinate) {
    long chunk = Math.floorDiv(blockCoordinate, CHUNK_WIDTH);
    return Math.floorMod(blockCoordinate, CHUNK_WIDTH) < CHUNK_WIDTH / 2 ? chunk - 1 : chunk;
  }

  /// A chunk's coordinates, wide enough for a cell outside the range a [ChunkPos] holds.
  ///
  /// @param cx the chunk's x coordinate
  /// @param cz the chunk's z coordinate
  private record Column(long cx, long cz) {}

  /// The chunks the request's cells lie in, each once, in the order the request first names them.
  static Set<ChunkPos> ofRequest(TransactionRequest request) {
    var chunks = new LinkedHashSet<ChunkPos>();
    for (List<Cell> unit : request.units()) {
      chunks.addAll(ofUnit(unit));
    }
    return chunks;
  }
}
