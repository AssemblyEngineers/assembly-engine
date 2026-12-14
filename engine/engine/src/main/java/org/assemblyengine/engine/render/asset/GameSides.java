package org.assemblyengine.engine.render.asset;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.engine.render.raster.Pose;

/// The light side the game gives the faces of an element turned exactly 45 degrees. Such a face
/// looks as nearly toward two sides, and the game's `FaceBakery` picks one from the float rounding
/// of the corners it bakes, so the pick depends on the element's box, origin and `rescale` and on
/// the variant, not only on the face's direction. This repeats that arithmetic for the three
/// corners the game reads, in the order of operations of the JOML 1.10.5 the game runs.
///
/// Java rounds `float` arithmetic the same on every platform, and the sines and cosines are the
/// fixed constants below, so the same model gives the same side everywhere. Only a [Face] leaves
/// this class: no `float` crosses the stage. An angle other than 45 or -45 has no tie, and the side
/// nearest the turned face is the game's.
final class GameSides {
  // The angle as the game reads it, a float.
  private static final float TURN = 45;
  private static final int QUARTER = 90;
  private static final int FULL = 360;
  // Dividing by 16 and multiplying by 0.0625 round alike, since 16 is a power of two.
  private static final float SIXTEENTH = 0.0625f;
  private static final float MIDDLE = 0.5f;

  // The sine and cosine of half of 45 degrees as the game's quaternion for an element's turn has
  // them: the cosine comes from the sine of the float angle. The test derives each constant.
  static final float HALF_TURN_SIN = 0.38268346f;
  static final float HALF_TURN_COS = 0.9238795f;
  // What `rescale` adds to the scale of the two axes across a turn of 45 degrees: one over the
  // cosine of the float angle, less one.
  static final float RESCALE = 0.41421354f;
  // The sine and cosine of half of the angle -90 k degrees as floats, for the quarter k of a
  // variant's x or y: the game turns by the negative of the variant's angle.
  static final float[] HALF_QUARTER_SIN = {0f, -0.70710677f, -1f, -0.70710677f};
  static final float[] HALF_QUARTER_COS = {1f, 0.70710677f, 0f, -0.70710677f};
  private static final Vec CENTER = new Vec(MIDDLE, MIDDLE, MIDDLE);

  /// A point or a direction, as `float`s.
  private record Vec(float x, float y, float z) {
    Vec minus(Vec other) {
      return new Vec(x - other.x, y - other.y, z - other.z);
    }

    Vec plus(Vec other) {
      return new Vec(x + other.x, y + other.y, z + other.z);
    }

    Vec times(Vec other) {
      return new Vec(x * other.x, y * other.y, z * other.z);
    }

    float dot(Vec other) {
      return x * other.x + (y * other.y + z * other.z);
    }

    Vec cross(Vec other) {
      return new Vec(
          y * other.z + -z * other.y, z * other.x + -x * other.z, x * other.y + -y * other.x);
    }

    Vec normalized() {
      float scale = 1.0f / (float) StrictMath.sqrt(x * x + (y * y + z * z));
      return new Vec(x * scale, y * scale, z * scale);
    }
  }

  /// The turn of a unit quaternion as a matrix with no shift (JOML's `Matrix4f.rotation`). An entry
  /// `mCR` is in column `C` and row `R`, as JOML names them.
  private record Matrix(
      float m00,
      float m01,
      float m02,
      float m10,
      float m11,
      float m12,
      float m20,
      float m21,
      float m22) {
    /// The matrix of the quaternion with the given parts, in JOML's order of operations.
    static Matrix of(float x, float y, float z, float w) {
      float w2 = w * w;
      float x2 = x * x;
      float y2 = y * y;
      float z2 = z * z;

      float zw = z * w;
      float dzw = zw + zw;
      float xy = x * y;
      float dxy = xy + xy;
      float xz = x * z;
      float dxz = xz + xz;

      float yw = y * w;
      float dyw = yw + yw;
      float yz = y * z;
      float dyz = yz + yz;
      float xw = x * w;
      float dxw = xw + xw;

      return new Matrix(
          w2 + x2 - z2 - y2,
          dxy + dzw,
          dxz - dyw,
          -dzw + dxy,
          y2 - z2 + w2 - x2,
          dyz + dxw,
          dyw + dxz,
          dyz - dxw,
          z2 - y2 - x2 + w2);
    }

    /// The vector turned, as JOML's `Matrix4f.transform` does for a matrix with no shift.
    Vec times(Vec v) {
      return new Vec(
          m00 * v.x + (m10 * v.y + m20 * v.z),
          m01 * v.x + (m11 * v.y + m21 * v.z),
          m02 * v.x + (m12 * v.y + m22 * v.z));
    }
  }

  private final Vec min;
  private final Vec max;
  private final Vec origin;
  private final Matrix turn;
  private final Vec scale;
  private final Matrix variant;

  /// The box and transforms used to bake an element's corners.
  private record BakeInputs(Vec min, Vec max, Vec origin, Matrix turn, Vec scale, Matrix variant) {}

  /// The element's box in cells, its origin, its turn and the scale `rescale` gives it, and the
  /// variant's turn.
  private GameSides(BakeInputs inputs) {
    this.min = inputs.min();
    this.max = inputs.max();
    this.origin = inputs.origin();
    this.turn = inputs.turn();
    this.scale = inputs.scale();
    this.variant = inputs.variant();
  }

  /// The game's sides for the faces of an element under a variant, or nothing when the element is
  /// not turned 45 degrees: it has no turn, its angle is not 45 or -45 as a float (the game reads
  /// every angle as a float), or its axis is one the game refuses. The variant's `x` and `y` are
  /// multiples of 90, which asset selection guarantees.
  static Optional<GameSides> of(ModelElement element, Orientation orientation) {
    if (!(element.rotation() instanceof ModelElement.About about)) {
      return Optional.empty();
    }

    float angle = about.angle().floatValue();
    int axis =
        switch (about.axis().toLowerCase(Locale.ROOT)) {
          case "x" -> 0;
          case "y" -> 1;
          case "z" -> 2;
          default -> -1;
        };

    if (Math.abs(angle) != TURN || axis < 0) {
      return Optional.empty();
    }
    // The sine of half the angle carries the angle's sign, and the quaternion has it on the axis.
    float sin = angle < 0 ? -HALF_TURN_SIN : HALF_TURN_SIN;
    Matrix turn =
        Matrix.of(axis == 0 ? sin : 0, axis == 1 ? sin : 0, axis == 2 ? sin : 0, HALF_TURN_COS);

    // `rescale` scales the two axes across the turn by one more than `RESCALE`.
    float across = about.rescale() ? 1 + RESCALE : 1;
    var scale = new Vec(axis == 0 ? 1 : across, axis == 1 ? 1 : across, axis == 2 ? 1 : across);

    var inputs =
        new BakeInputs(
            point(element.from()),
            point(element.to()),
            point(about.origin()),
            turn,
            scale,
            variant(orientation));
    return Optional.of(new GameSides(inputs));
  }

  /// A point of a model in cells, the numbers read as floats as the game reads them.
  private static Vec point(List<AssetJson.Num> numbers) {
    return new Vec(
        numbers.get(0).floatValue() * SIXTEENTH,
        numbers.get(1).floatValue() * SIXTEENTH,
        numbers.get(2).floatValue() * SIXTEENTH);
  }

  /// The variant's turn, as the game's `BlockModelRotation` makes it: the quaternion of `y` and
  /// then `x`, each by the negative of its angle, as a matrix.
  private static Matrix variant(Orientation orientation) {
    int quarterX = Math.floorMod(orientation.x(), FULL) / QUARTER;
    int quarterY = Math.floorMod(orientation.y(), FULL) / QUARTER;
    float sinX = HALF_QUARTER_SIN[quarterX];
    float cosX = HALF_QUARTER_COS[quarterX];
    float sinY = HALF_QUARTER_SIN[quarterY];
    float cosY = HALF_QUARTER_COS[quarterY];

    // JOML's `rotateYXZ(y, x, 0)` on the identity quaternion.
    return Matrix.of(cosY * sinX, sinY * cosX, -(sinY * sinX), cosY * cosX);
  }

  /// The three corners of a side's rectangle that the game reads, in its order (`FaceInfo`). Each
  /// corner picks, for x, y and z, the element's `from` (0) or `to` (1).
  private static int[][] corners(Face side) {
    return switch (side) {
      case DOWN -> new int[][] {{0, 0, 1}, {0, 0, 0}, {1, 0, 0}};
      case UP -> new int[][] {{0, 1, 0}, {0, 1, 1}, {1, 1, 1}};
      case NORTH -> new int[][] {{1, 1, 0}, {1, 0, 0}, {0, 0, 0}};
      case SOUTH -> new int[][] {{0, 1, 1}, {0, 0, 1}, {1, 0, 1}};
      case WEST -> new int[][] {{0, 1, 0}, {0, 0, 0}, {0, 0, 1}};
      case EAST -> new int[][] {{1, 1, 1}, {1, 0, 1}, {1, 0, 0}};
    };
  }

  /// A corner of the box after the element's turn and then the variant's, about the element's
  /// origin and the middle of the cell (`FaceBakery.bakeVertex`).
  private Vec bake(int[] corner) {
    var point =
        new Vec(
            corner[0] == 0 ? min.x() : max.x(),
            corner[1] == 0 ? min.y() : max.y(),
            corner[2] == 0 ? min.z() : max.z());
    Vec turned = turn.times(point.minus(origin)).times(scale).plus(origin);
    return variant.times(turned.minus(CENTER)).plus(CENTER);
  }

  /// The side the game gives the face named for a side, which it reads from the normal of the three
  /// baked corners (`FaceBakery.calculateFacing`): the first of the six, in the game's order, with
  /// the greatest positive dot product with it, and up when none is positive. A normal that is not
  /// a number is positive with none, so it gives up, as the game's does.
  Face side(Face named) {
    int[][] corners = corners(named);
    Vec first = bake(corners[0]);
    Vec middle = bake(corners[1]);
    Vec last = bake(corners[2]);

    Vec normal = last.minus(middle).cross(first.minus(middle)).normalized();
    Face best = Face.UP;
    float bestDot = 0;

    for (Face face : Face.values()) {
      Pose.Vec direction = face.direction();
      float dot =
          normal.dot(new Vec((float) direction.x(), (float) direction.y(), (float) direction.z()));
      if (dot > bestDot) {
        best = face;
        bestDot = dot;
      }
    }

    return best;
  }
}
