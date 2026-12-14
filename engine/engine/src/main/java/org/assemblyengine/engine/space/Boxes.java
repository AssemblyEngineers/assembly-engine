package org.assemblyengine.engine.space;

import java.util.Collection;
import java.util.Optional;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// What the engine asks of a [Box] beyond holding it: the smallest box around some cells, and
/// whether one box holds or meets another.
public final class Boxes {
  private Boxes() {}

  /// The smallest box that holds every cell, or nothing when there are none.
  public static Optional<Box> around(Collection<Position> cells) {
    if (cells.isEmpty()) {
      return Optional.empty();
    }

    long minX = Long.MAX_VALUE;
    long minY = Long.MAX_VALUE;
    long minZ = Long.MAX_VALUE;
    long maxX = Long.MIN_VALUE;
    long maxY = Long.MIN_VALUE;
    long maxZ = Long.MIN_VALUE;

    for (Position at : cells) {
      minX = Math.min(minX, at.x());
      minY = Math.min(minY, at.y());
      minZ = Math.min(minZ, at.z());
      maxX = Math.max(maxX, at.x());
      maxY = Math.max(maxY, at.y());
      maxZ = Math.max(maxZ, at.z());
    }

    return Optional.of(new Box(new Position(minX, minY, minZ), new Position(maxX, maxY, maxZ)));
  }

  /// Whether every cell of the inner box is a cell of the outer one.
  public static boolean contains(Box outer, Box inner) {
    return outer.min().x() <= inner.min().x()
        && outer.min().y() <= inner.min().y()
        && outer.min().z() <= inner.min().z()
        && inner.max().x() <= outer.max().x()
        && inner.max().y() <= outer.max().y()
        && inner.max().z() <= outer.max().z();
  }

  /// Whether the two boxes have a cell in common.
  public static boolean overlaps(Box first, Box second) {
    return first.min().x() <= second.max().x()
        && second.min().x() <= first.max().x()
        && first.min().y() <= second.max().y()
        && second.min().y() <= first.max().y()
        && first.min().z() <= second.max().z()
        && second.min().z() <= first.max().z();
  }
}
