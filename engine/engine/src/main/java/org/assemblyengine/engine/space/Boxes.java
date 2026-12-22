package org.assemblyengine.engine.space;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// What the engine asks of a [Box] beyond holding it: the smallest box around some cells, whether
/// one box holds or meets another, and the cells inside one.
public final class Boxes {
  private Boxes() {}

  /// The cells of the box by y, then z, then x, each made as it is asked for.
  public static Stream<Position> cells(Box box) {
    Position min = box.min();
    Position max = box.max();

    return LongStream.rangeClosed(min.y(), max.y())
        .boxed()
        .flatMap(y ->
            LongStream.rangeClosed(min.z(), max.z())
                .boxed()
                .flatMap(z ->
                    LongStream.rangeClosed(min.x(), max.x()).mapToObj(x -> new Position(x, y, z))));
  }

  /// The cells of the area that lie in one of the boxes, each once. The area is halved until a box
  /// holds all of a part or none meets it, so many boxes over the same cells cost little more than
  /// one.
  public static Stream<Position> cells(Box area, List<Box> boxes) {
    List<Box> near = boxes.stream().filter(box -> overlaps(box, area)).toList();
    if (near.isEmpty()) {
      return Stream.empty();
    }

    return near.stream().anyMatch(box -> contains(box, area))
        ? cells(area)
        : halves(area).flatMap(half -> cells(half, near));
  }

  /// The two halves of a box of more than one cell, cut across the axis it is longest on.
  private static Stream<Box> halves(Box box) {
    Position min = box.min();
    Position max = box.max();
    // A box can be wider than a signed long holds, so the widths are read unsigned.
    long x = max.x() - min.x();
    long y = max.y() - min.y();
    long z = max.z() - min.z();

    if (Long.compareUnsigned(x, y) >= 0 && Long.compareUnsigned(x, z) >= 0) {
      long last = min.x() + (x >>> 1);
      return Stream.of(
          new Box(min, new Position(last, max.y(), max.z())),
          new Box(new Position(last + 1, min.y(), min.z()), max));
    }
    if (Long.compareUnsigned(z, y) >= 0) {
      long last = min.z() + (z >>> 1);
      return Stream.of(
          new Box(min, new Position(max.x(), max.y(), last)),
          new Box(new Position(min.x(), min.y(), last + 1), max));
    }
    long last = min.y() + (y >>> 1);
    return Stream.of(
        new Box(min, new Position(max.x(), last, max.z())),
        new Box(new Position(min.x(), last + 1, min.z()), max));
  }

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
