package org.assemblyengine.world.physics;

import java.util.Optional;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// Coordinate operations for physical rules at the limits of the position domain.
final class PhysicsCoordinates {
  private static final int NO_OFFSET = 0;
  private static final int NEGATIVE_ONE = -1;
  private static final int POSITIVE_ONE = 1;

  private PhysicsCoordinates() {}

  /// The adjacent position, or empty when the neighbor is beyond the domain.
  static Optional<Position> step(Position at, Side side) {
    return switch (side) {
      case DOWN -> offset(at, NO_OFFSET, NEGATIVE_ONE, NO_OFFSET);
      case UP -> offset(at, NO_OFFSET, POSITIVE_ONE, NO_OFFSET);
      case NORTH -> offset(at, NO_OFFSET, NO_OFFSET, NEGATIVE_ONE);
      case SOUTH -> offset(at, NO_OFFSET, NO_OFFSET, POSITIVE_ONE);
      case WEST -> offset(at, NEGATIVE_ONE, NO_OFFSET, NO_OFFSET);
      case EAST -> offset(at, POSITIVE_ONE, NO_OFFSET, NO_OFFSET);
    };
  }

  /// The offset position, or empty when any coordinate is beyond the domain.
  static Optional<Position> offset(Position at, long dx, long dy, long dz) {
    try {
      return Optional.of(
          new Position(
              Math.addExact(at.x(), dx), Math.addExact(at.y(), dy), Math.addExact(at.z(), dz)));
    } catch (ArithmeticException outside) {
      return Optional.empty();
    }
  }
}
