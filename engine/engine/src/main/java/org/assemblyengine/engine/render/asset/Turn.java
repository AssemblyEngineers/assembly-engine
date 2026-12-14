package org.assemblyengine.engine.render.asset;

import org.assemblyengine.engine.render.raster.Pose;

/// A linear map of space followed by a shift: how a model turns its elements, once for an element's
/// own `rotation` and once for the variant's `x` and `y`. The arithmetic is `double` with
/// `StrictMath`, and a turn by a multiple of 90 degrees uses exact sines and cosines, so a box
/// turned a quarter stays exactly on the grid.
///
/// @param row0 the first row of the matrix
/// @param row1 the second row
/// @param row2 the third row
/// @param shift the point the origin goes to
record Turn(Pose.Vec row0, Pose.Vec row1, Pose.Vec row2, Pose.Vec shift) {
  /// The turn that moves nothing.
  static final Turn NONE =
      new Turn(
          new Pose.Vec(1, 0, 0),
          new Pose.Vec(0, 1, 0),
          new Pose.Vec(0, 0, 1),
          new Pose.Vec(0, 0, 0));

  private static final double FULL = 360.0;
  private static final double QUARTER = 90.0;
  private static final double[] QUARTER_COS = {1, 0, -1, 0};
  private static final double[] QUARTER_SIN = {0, 1, 0, -1};

  /// The turn about an axis through the origin by an angle, counterclockwise seen from the axis's
  /// positive end (right-handed), as the game turns an element. An axis other than `x`, `y` or `z`
  /// turns nothing.
  static Turn about(String axis, double degrees) {
    double reduced = ((degrees % FULL) + FULL) % FULL;
    double cos;
    double sin;
    if (reduced % QUARTER == 0) {
      int quarter = (int) (reduced / QUARTER);
      cos = QUARTER_COS[quarter];
      sin = QUARTER_SIN[quarter];
    } else {
      double radians = StrictMath.toRadians(reduced);
      cos = StrictMath.cos(radians);
      sin = StrictMath.sin(radians);
    }

    var zero = new Pose.Vec(0, 0, 0);
    return switch (axis) {
      case "x" ->
          new Turn(
              new Pose.Vec(1, 0, 0), new Pose.Vec(0, cos, -sin), new Pose.Vec(0, sin, cos), zero);
      case "y" ->
          new Turn(
              new Pose.Vec(cos, 0, sin), new Pose.Vec(0, 1, 0), new Pose.Vec(-sin, 0, cos), zero);
      case "z" ->
          new Turn(
              new Pose.Vec(cos, -sin, 0), new Pose.Vec(sin, cos, 0), new Pose.Vec(0, 0, 1), zero);
      default -> NONE;
    };
  }

  /// The turn followed by a scaling of each axis, about the origin.
  Turn scaled(Pose.Vec factors) {
    return new Turn(
        row0.times(factors.x()), row1.times(factors.y()), row2.times(factors.z()), shift);
  }

  /// The same linear map, working about a point instead of the origin, which stays where it is.
  /// This turn must have no shift.
  Turn around(Pose.Vec pivot) {
    return new Turn(row0, row1, row2, pivot.minus(direction(pivot)));
  }

  /// The turn about the origin that undoes this one's linear map, for a turn that does not scale:
  /// its transpose. The shift is not undone.
  Turn inverse() {
    return new Turn(
        new Pose.Vec(row0.x(), row1.x(), row2.x()),
        new Pose.Vec(row0.y(), row1.y(), row2.y()),
        new Pose.Vec(row0.z(), row1.z(), row2.z()),
        new Pose.Vec(0, 0, 0));
  }

  /// This turn and then another.
  Turn then(Turn next) {
    Pose.Vec column0 = new Pose.Vec(row0.x(), row1.x(), row2.x());
    Pose.Vec column1 = new Pose.Vec(row0.y(), row1.y(), row2.y());
    Pose.Vec column2 = new Pose.Vec(row0.z(), row1.z(), row2.z());

    return new Turn(
        product(next.row0, column0, column1, column2),
        product(next.row1, column0, column1, column2),
        product(next.row2, column0, column1, column2),
        next.point(shift));
  }

  // One row of a product: a row of the second matrix against the columns of the first.
  private static Pose.Vec product(
      Pose.Vec row, Pose.Vec column0, Pose.Vec column1, Pose.Vec column2) {
    return new Pose.Vec(row.dot(column0), row.dot(column1), row.dot(column2));
  }

  /// Where a point goes.
  Pose.Vec point(Pose.Vec at) {
    return direction(at).plus(shift);
  }

  /// Where a direction goes: the point's move without the shift.
  Pose.Vec direction(Pose.Vec vector) {
    return new Pose.Vec(row0.dot(vector), row1.dot(vector), row2.dot(vector));
  }
}
