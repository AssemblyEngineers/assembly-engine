package org.assemblyengine.cli;

import java.math.BigInteger;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Range;

/// Computes a handle's snapped position without overflowing intermediate arithmetic.
final class ToolMotion {
  private ToolMotion() {}

  /// Holds fixed axes and clamps movable axes to the latest range after snapping.
  static Optional<Point> move(Handle handle, HandlePoint current, Point requested) {
    return point(
        axis(handle, Axis.X, current, requested),
        axis(handle, Axis.Y, current, requested),
        axis(handle, Axis.Z, current, requested));
  }

  /// Snaps a new point's movable coordinates without borrowing another point's range.
  static Point insert(Handle handle, Point requested) {
    return new Point(
        insertAxis(handle, Axis.X, requested),
        insertAxis(handle, Axis.Y, requested),
        insertAxis(handle, Axis.Z, requested));
  }

  /// Snaps a movable coordinate and leaves a fixed coordinate as supplied.
  private static long insertAxis(Handle handle, Axis axis, Point requested) {
    long value = coordinate(requested, axis);
    return handle.axes().contains(axis)
        ? exact(rounded(value, handle.snap())).orElseThrow()
        : value;
  }

  /// Computes one axis in unbounded arithmetic before checking the API's coordinate width.
  private static OptionalLong axis(Handle handle, Axis axis, HandlePoint current, Point requested) {
    if (!handle.axes().contains(axis)) {
      return OptionalLong.of(coordinate(current.position(), axis));
    }
    BigInteger rounded = rounded(coordinate(requested, axis), handle.snap());
    if (current.range().isPresent()) {
      Range range = current.range().orElseThrow();
      rounded =
          rounded
              .max(BigInteger.valueOf(coordinate(range.min(), axis)))
              .min(BigInteger.valueOf(coordinate(range.max(), axis)));
    }
    return exact(rounded);
  }

  /// Selects a coordinate of a point.
  private static long coordinate(Point point, Axis axis) {
    return switch (axis) {
      case X -> point.x();
      case Y -> point.y();
      case Z -> point.z();
    };
  }

  /// Rounds a signed coordinate with ties toward positive infinity.
  private static BigInteger rounded(long requested, long snap) {
    BigInteger value = BigInteger.valueOf(requested);
    BigInteger step = BigInteger.valueOf(snap);
    BigInteger remainder = value.mod(step);
    BigInteger rounded = value.subtract(remainder);
    if (remainder.shiftLeft(1).compareTo(step) >= 0) {
      rounded = rounded.add(step);
    }
    return rounded;
  }

  /// Clamps the exact result to the API's signed integer range.
  private static OptionalLong exact(BigInteger rounded) {
    return OptionalLong.of(
        rounded
            .max(BigInteger.valueOf(Long.MIN_VALUE))
            .min(BigInteger.valueOf(Long.MAX_VALUE))
            .longValueExact());
  }

  /// Gives a position only when all three coordinates are representable.
  private static Optional<Point> point(OptionalLong x, OptionalLong y, OptionalLong z) {
    if (x.isEmpty() || y.isEmpty() || z.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Point(x.orElseThrow(), y.orElseThrow(), z.orElseThrow()));
  }
}
