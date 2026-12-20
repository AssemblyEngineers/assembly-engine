package org.assemblyengine.engine.render.raster;

import org.assemblyengine.engine.command.RenderCamera;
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
  // Straight up or straight down, where a tilt stops.
  private static final double QUARTER_TURN = StrictMath.toRadians(90.0);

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
    Span span = span(frame);

    Look look = look(view, span.reach());
    double focal = (HEIGHT / 2.0) / StrictMath.tan(HALF_FIELD);

    Vec right = look.forward().cross(look.up());
    return new Pose(span.center().plus(look.offset()), look.forward(), look.up(), right, focal);
  }

  /// The pose of a view of a frame seen from a camera. The default camera takes the path of
  /// [#of(View, Frame)] unchanged, so its images keep their bytes. A moved camera orbits, tilts,
  /// backs off from or closes on a target that is the frame's center moved by the shift. The
  /// bearing is clockwise from north seen from above, with east at x and north at negative z.
  public static Pose of(View view, Frame frame, RenderCamera camera) {
    if (camera.isDefault()) {
      return of(view, frame);
    }

    return moved(view, span(frame), camera);
  }

  /// The center of a frame and the distance at which a sphere around it fills the image's height.
  private record Span(Vec center, double reach) {}

  /// The span of a frame, which does not depend on the view or the camera.
  private static Span span(Frame frame) {
    Position min = frame.min();
    Position max = frame.max();
    double width = max.x() - min.x() + 1.0;
    double height = max.y() - min.y() + 1.0;
    double depth = max.z() - min.z() + 1.0;

    var center = new Vec(min.x() + width / 2, min.y() + height / 2, min.z() + depth / 2);
    double sphere = StrictMath.sqrt(width * width + height * height + depth * depth);
    return new Span(center, sphere / (2 * StrictMath.sin(HALF_FIELD)));
  }

  /// A view's own bearing from north, clockwise, and elevation, both in radians, which a moved
  /// camera starts from.
  private record Stance(double bearing, double elevation) {}

  /// The bearing and elevation of the eye of a view's own pose, as [#look] fixes its offset.
  private static Stance stance(View view) {
    return switch (view) {
      case TOP -> new Stance(StrictMath.toRadians(180), QUARTER_TURN);
      case ISO -> new Stance(StrictMath.toRadians(135), StrictMath.asin(1 / StrictMath.sqrt(3)));
    };
  }

  /// The pose of a moved camera: the eye at the target and the offset, looking back along it. The
  /// elevation stops at the zenith and the nadir, so a tilt past them never flips the image.
  private static Pose moved(View view, Span span, RenderCamera camera) {
    Stance base = stance(view);
    double bearing = base.bearing() + StrictMath.toRadians(camera.orbit());
    double elevation =
        Math.max(
            -QUARTER_TURN,
            Math.min(QUARTER_TURN, base.elevation() + StrictMath.toRadians(camera.tilt())));

    var horizontal = new Vec(StrictMath.sin(bearing), 0, -StrictMath.cos(bearing));
    double cos = StrictMath.cos(elevation);
    double sin = StrictMath.sin(elevation);
    var toEye = horizontal.times(cos).plus(new Vec(0, sin, 0));

    var target = span.center().plus(new Vec(camera.shiftX(), camera.shiftY(), camera.shiftZ()));
    double distance = span.reach() * (camera.distance() / 100.0);

    Vec up = horizontal.times(-sin).plus(new Vec(0, cos, 0));
    Vec forward = toEye.times(-1);
    double focal = (HEIGHT / 2.0) / StrictMath.tan(HALF_FIELD);

    return new Pose(target.plus(toEye.times(distance)), forward, up, forward.cross(up), focal);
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
