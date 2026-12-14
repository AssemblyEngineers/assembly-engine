package org.assemblyengine.engine.render.raster;

import org.assemblyengine.sync.protocol.Position;

/// Where an image is drawn from: the eye, the directions it looks and turns toward, and the
/// distance of the image plane in pixels. Two images with equal look and frame have equal poses.
/// The arithmetic is in `double` with `StrictMath`, so it gives the same bits on every platform,
/// and no value of it leaves the render: only the pixels do.
///
/// @param eye the eye, in the plan's coordinates
/// @param forward the direction it looks
/// @param up the direction toward the top of the image
/// @param right the direction toward the right of the image, `cross(forward, up)`
/// @param focal the distance of the image plane in pixels, the half height over the tangent of half
///   the vertical field of view
public record Pose(Vec eye, Vec forward, Vec up, Vec right, double focal) {
  /// The image's width in pixels. Width, height and the field of view are fixed, so every image has
  /// the same size.
  public static final int WIDTH = 1600;

  /// The image's height in pixels.
  public static final int HEIGHT = 900;

  private static final double HALF_FIELD = StrictMath.toRadians(35.0);

  /// A point or a direction.
  ///
  /// @param x along x, east
  /// @param y along y, up
  /// @param z along z, south
  public record Vec(double x, double y, double z) {
    /// The sum with another vector.
    public Vec plus(Vec other) {
      return new Vec(x + other.x, y + other.y, z + other.z);
    }

    /// The cross product with another vector.
    public Vec cross(Vec other) {
      return new Vec(
          y * other.z - z * other.y, z * other.x - x * other.z, x * other.y - y * other.x);
    }

    /// The difference from another vector.
    public Vec minus(Vec other) {
      return new Vec(x - other.x, y - other.y, z - other.z);
    }

    /// Every component multiplied by a factor.
    public Vec times(double factor) {
      return new Vec(x * factor, y * factor, z * factor);
    }

    /// The dot product with another vector.
    public double dot(Vec other) {
      return x * other.x + y * other.y + z * other.z;
    }
  }

  /// How a view looks at the frame's center: where its eye is from the center, and its directions.
  private record Look(Vec offset, Vec forward, Vec up) {}

  /// The pose of a view of a frame: the eye at the distance from the frame's center at which a
  /// sphere around the frame fills the image's height.
  public static Pose of(View view, Frame frame) {
    Position min = frame.min();
    Position max = frame.max();
    double width = max.x() - min.x() + 1.0;
    double height = max.y() - min.y() + 1.0;
    double depth = max.z() - min.z() + 1.0;

    var center = new Vec(min.x() + width / 2, min.y() + height / 2, min.z() + depth / 2);
    double sphere = StrictMath.sqrt(width * width + height * height + depth * depth);
    double reach = sphere / (2 * StrictMath.sin(HALF_FIELD));

    Look look = look(view, reach);
    double focal = (HEIGHT / 2.0) / StrictMath.tan(HALF_FIELD);

    Vec right = look.forward().cross(look.up());
    return new Pose(center.plus(look.offset()), look.forward(), look.up(), right, focal);
  }

  /// The offset from the center and the directions of a view, for an eye at a distance.
  private static Look look(View view, double reach) {
    double diagonal = StrictMath.sqrt(3);
    double tilt = StrictMath.sqrt(6);

    return switch (view) {
      case TOP -> new Look(new Vec(0, reach, 0), new Vec(0, -1, 0), new Vec(0, 0, -1));
      case ISO ->
          new Look(
              new Vec(reach / diagonal, reach / diagonal, reach / diagonal),
              new Vec(-1 / diagonal, -1 / diagonal, -1 / diagonal),
              new Vec(-1 / tilt, 2 / tilt, -1 / tilt));
    };
  }
}
