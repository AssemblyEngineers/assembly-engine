package org.assemblyengine.world;

import java.util.Comparator;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// What the kernel does with a [Position] beyond holding it: the order of a cell file, the cell
/// next to a cell, and the move to and from the sync protocol's position type. The two types are
/// separate because the sync protocol module does not depend on the extension API.
public final class Coordinates {
  /// The count of cells along x, and along z, that a chunk covers.
  public static final int CHUNK_SIZE = 16;

  /// Ascending order of y, then of z, then of x: the order of a cell file and of a snapshot's
  /// cells.
  public static final Comparator<Position> BOTTOM_UP =
      Comparator.comparingLong(Position::y)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::x);

  private Coordinates() {}

  /// The cell next to a cell on a side.
  public static Position step(Position at, Side side) {
    return switch (side) {
      case DOWN -> offset(at, 0, -1, 0);
      case UP -> offset(at, 0, 1, 0);
      case NORTH -> offset(at, 0, 0, -1);
      case SOUTH -> offset(at, 0, 0, 1);
      case WEST -> offset(at, -1, 0, 0);
      case EAST -> offset(at, 1, 0, 0);
    };
  }

  /// The cell a given number of cells away along each axis.
  public static Position offset(Position at, long dx, long dy, long dz) {
    return new Position(at.x() + dx, at.y() + dy, at.z() + dz);
  }

  /// The API position of a sync protocol position.
  public static Position fromSync(org.assemblyengine.sync.protocol.Position at) {
    return new Position(at.x(), at.y(), at.z());
  }

  /// The sync protocol position of an API position.
  public static org.assemblyengine.sync.protocol.Position toSync(Position at) {
    return new org.assemblyengine.sync.protocol.Position(at.x(), at.y(), at.z());
  }
}
