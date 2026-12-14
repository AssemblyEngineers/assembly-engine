package org.assemblyengine.engine.render.asset;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.assemblyengine.engine.render.raster.Face;

/// Works out the whole numbers of one face of an element in a scene tile: its four corners, turned
/// by the element's `rotation` and then by the variant's `x` and `y`, and its texture coordinates.
/// The arithmetic is exact decimal arithmetic on the model's numbers as written, with the sines and
/// cosines as fixed decimals of 20 places, and the one step that loses anything is the rounding of
/// each result half up to a whole number. A `double` or a shorter constant puts a corner that lies
/// a hair from a half on the other side of it.
final class SceneFaces {
  private static final BigDecimal SIXTEEN = BigDecimal.valueOf(16);
  // Units in a model unit, and texture units in a model unit.
  private static final BigDecimal UNITS = BigDecimal.valueOf(4);
  private static final BigDecimal TEXTURE_UNITS = BigDecimal.valueOf(64);
  private static final BigDecimal HALF = new BigDecimal("0.5");
  private static final BigDecimal SIN_22_5 = new BigDecimal("0.38268343236508977173");
  private static final BigDecimal COS_22_5 = new BigDecimal("0.92387953251128675613");
  private static final BigDecimal SIN_45 = new BigDecimal("0.70710678118654752440");
  private static final BigDecimal COS_45 = new BigDecimal("0.70710678118654752440");
  private static final BigDecimal SECANT_22_5 = new BigDecimal("1.08239220029239396880");
  private static final BigDecimal SECANT_45 = new BigDecimal("1.41421356237309504880");
  private static final BigDecimal ANGLE_22_5 = new BigDecimal("22.5");
  private static final BigDecimal ANGLE_45 = BigDecimal.valueOf(45);
  private static final int QUARTER = 90;
  private static final int QUARTERS = 4;
  private static final int AXES = 3;
  private static final boolean MIN = false;
  private static final boolean MAX = true;

  private SceneFaces() {}

  /// A corner of an element's box: on each axis, its `to` or its `from`.
  private record Corner(boolean maxX, boolean maxY, boolean maxZ) {}

  /// The corners of the face of a side, each counterclockwise seen from outside the face, in the
  /// order the game's `FaceInfo` gives them.
  private static List<Corner> corners(Face side) {
    return switch (side) {
      case DOWN ->
          List.of(
              new Corner(MIN, MIN, MAX),
              new Corner(MIN, MIN, MIN),
              new Corner(MAX, MIN, MIN),
              new Corner(MAX, MIN, MAX));
      case UP ->
          List.of(
              new Corner(MIN, MAX, MIN),
              new Corner(MIN, MAX, MAX),
              new Corner(MAX, MAX, MAX),
              new Corner(MAX, MAX, MIN));
      case NORTH ->
          List.of(
              new Corner(MAX, MAX, MIN),
              new Corner(MAX, MIN, MIN),
              new Corner(MIN, MIN, MIN),
              new Corner(MIN, MAX, MIN));
      case SOUTH ->
          List.of(
              new Corner(MIN, MAX, MAX),
              new Corner(MIN, MIN, MAX),
              new Corner(MAX, MIN, MAX),
              new Corner(MAX, MAX, MAX));
      case WEST ->
          List.of(
              new Corner(MIN, MAX, MIN),
              new Corner(MIN, MIN, MIN),
              new Corner(MIN, MIN, MAX),
              new Corner(MIN, MAX, MAX));
      case EAST ->
          List.of(
              new Corner(MAX, MAX, MAX),
              new Corner(MAX, MIN, MAX),
              new Corner(MAX, MIN, MIN),
              new Corner(MAX, MAX, MIN));
    };
  }

  /// The twenty numbers of the quad of one face of an element, relative to the cell's corner: for
  /// each corner in order its `x`, `y` and `z` in sixty-fourths of a block and its `u` and `v` in
  /// sixty-fourths of a model unit. The element's numbers must be in range ([ModelNumbers]), so
  /// that every number is a whole number an `int` holds.
  static int[] numbers(
      Face side, ModelElement element, ModelElement.Face face, Orientation orientation) {
    List<BigDecimal> uv = face.uv().isEmpty() ? defaultUv(side, element) : decimals(face.uv());
    List<Corner> corners = corners(side);
    int turn = face.rotation() / QUARTER;
    var numbers = new int[SceneQuad.NUMBERS];

    for (int k = 0; k < QUARTERS; k++) {
      BigDecimal[] point = corner(corners.get(k), element);
      point = elementTurn(point, element.rotation());
      point = variantTurn(point, orientation);
      for (int axis = 0; axis < AXES; axis++) {
        numbers[5 * k + axis] = rounded(point[axis].multiply(UNITS));
      }

      // Vertex k takes the corner (k + rotation / 90) mod 4 of the cycle (u0, v0), (u0, v1),
      // (u1, v1), (u1, v0).
      int texture = (k + turn) % QUARTERS;
      BigDecimal u = texture < 2 ? uv.get(0) : uv.get(2);
      BigDecimal v = texture == 0 || texture == 3 ? uv.get(1) : uv.get(3);
      numbers[5 * k + 3] = rounded(u.multiply(TEXTURE_UNITS));
      numbers[5 * k + 4] = rounded(v.multiply(TEXTURE_UNITS));
    }
    return numbers;
  }

  /// The side a face's `cullface` names once the variant's `x` and then its `y` turn it, or none
  /// when it names no side.
  static Optional<Face> cull(ModelElement.Face face, Orientation orientation) {
    return Face.named(face.cullface()).map(side -> turned(side, orientation));
  }

  /// The side the variant's turns take a side to: a quarter about x takes `up` to `north`, `north`
  /// to `down`, `down` to `south` and `south` to `up`, and a quarter about y takes `north` to
  /// `east`, `east` to `south`, `south` to `west` and `west` to `north`.
  static Face turned(Face side, Orientation orientation) {
    Face turned = side;
    for (int i = 0; i < quarters(orientation.x()); i++) {
      turned =
          switch (turned) {
            case UP -> Face.NORTH;
            case NORTH -> Face.DOWN;
            case DOWN -> Face.SOUTH;
            case SOUTH -> Face.UP;
            case WEST, EAST -> turned;
          };
    }

    for (int i = 0; i < quarters(orientation.y()); i++) {
      turned =
          switch (turned) {
            case NORTH -> Face.EAST;
            case EAST -> Face.SOUTH;
            case SOUTH -> Face.WEST;
            case WEST -> Face.NORTH;
            case UP, DOWN -> turned;
          };
    }
    return turned;
  }

  /// Whether the element spans its cell before any turn: its `from` at most 0 and its `to` at least
  /// 16 on every axis.
  static boolean cubeLike(ModelElement element) {
    for (int axis = 0; axis < AXES; axis++) {
      if (element.from().get(axis).signum() > 0 || element.to().get(axis).compareTo(SIXTEEN) < 0) {
        return false;
      }
    }
    return true;
  }

  /// The quarter turns of a variant's angle, taken modulo 360 degrees.
  private static int quarters(int degrees) {
    return Math.floorMod(degrees, QUARTER * QUARTERS) / QUARTER;
  }

  /// A corner of the element's box, from its `from` and `to` as they stand.
  private static BigDecimal[] corner(Corner corner, ModelElement element) {
    return new BigDecimal[] {
      (corner.maxX() ? element.to() : element.from()).get(0).decimal(),
      (corner.maxY() ? element.to() : element.from()).get(1).decimal(),
      (corner.maxZ() ? element.to() : element.from()).get(2).decimal()
    };
  }

  /// The texture numbers a face without `uv` takes from its element's `from` and `to` as written.
  private static List<BigDecimal> defaultUv(Face side, ModelElement element) {
    List<BigDecimal> from = decimals(element.from());
    List<BigDecimal> to = decimals(element.to());
    return switch (side) {
      case DOWN -> List.of(from.get(0), less(to.get(2)), to.get(0), less(from.get(2)));
      case UP -> List.of(from.get(0), from.get(2), to.get(0), to.get(2));
      case NORTH -> List.of(less(to.get(0)), less(to.get(1)), less(from.get(0)), less(from.get(1)));
      case SOUTH -> List.of(from.get(0), less(to.get(1)), to.get(0), less(from.get(1)));
      case WEST -> List.of(from.get(2), less(to.get(1)), to.get(2), less(from.get(1)));
      case EAST -> List.of(less(to.get(2)), less(to.get(1)), less(from.get(2)), less(from.get(1)));
    };
  }

  /// Sixteen less the number.
  private static BigDecimal less(BigDecimal number) {
    return SIXTEEN.subtract(number);
  }

  /// A point turned right-handed about the element's axis through its origin, then scaled across
  /// the turn with `rescale`. Taking the two axes across the turn in the order that follows the
  /// axis (y and z for x, z and x for y, x and y for z) makes one formula serve all three.
  private static BigDecimal[] elementTurn(BigDecimal[] point, ModelElement.Rotation rotation) {
    if (!(rotation instanceof ModelElement.About about)) {
      return point;
    }

    int axis = "xyz".indexOf(about.axis().toLowerCase(Locale.ROOT));
    int u = (axis + 1) % AXES;
    int v = (axis + 2) % AXES;
    Spin spin = Spin.of(about.angle());
    BigDecimal fromU = point[u].subtract(about.origin().get(u).decimal());
    BigDecimal fromV = point[v].subtract(about.origin().get(v).decimal());

    BigDecimal turnedU = fromU.multiply(spin.cos()).subtract(fromV.multiply(spin.sin()));
    BigDecimal turnedV = fromU.multiply(spin.sin()).add(fromV.multiply(spin.cos()));
    if (about.rescale()) {
      turnedU = turnedU.multiply(spin.secant());
      turnedV = turnedV.multiply(spin.secant());
    }

    BigDecimal[] turned = point.clone();
    turned[u] = turnedU.add(about.origin().get(u).decimal());
    turned[v] = turnedV.add(about.origin().get(v).decimal());
    return turned;
  }

  /// The sine and cosine of an element's angle, and the scale `rescale` gives across the turn.
  ///
  /// @param sin the sine, negative for a negative angle
  /// @param cos the cosine
  /// @param secant one over the cosine of 22.5 degrees for an angle of 22.5 or -22.5, and of 45
  ///   degrees for any other, 0 among them, as the game's `FaceBakery` scales
  private record Spin(BigDecimal sin, BigDecimal cos, BigDecimal secant) {
    /// The spin of an angle the reader allows: -45, -22.5, 0, 22.5 or 45.
    static Spin of(AssetJson.Num angle) {
      Spin positive;
      if (angle.compareTo(ANGLE_22_5) == 0 || angle.compareTo(ANGLE_22_5.negate()) == 0) {
        positive = new Spin(SIN_22_5, COS_22_5, SECANT_22_5);
      } else if (angle.compareTo(ANGLE_45) == 0 || angle.compareTo(ANGLE_45.negate()) == 0) {
        positive = new Spin(SIN_45, COS_45, SECANT_45);
      } else {
        positive = new Spin(BigDecimal.ZERO, BigDecimal.ONE, SECANT_45);
      }
      return angle.signum() < 0
          ? new Spin(positive.sin().negate(), positive.cos(), positive.secant())
          : positive;
    }
  }

  private static List<BigDecimal> decimals(List<AssetJson.Num> numbers) {
    return numbers.stream().map(AssetJson.Num::decimal).toList();
  }

  /// A point turned about the middle of the cell by the variant's `x` and then its `y`, a quarter
  /// at a time: about x a point at `(x, y, z)` from the middle goes to `(x, z, -y)`, and about y to
  /// `(-z, y, x)`.
  private static BigDecimal[] variantTurn(BigDecimal[] point, Orientation orientation) {
    BigDecimal[] turned = point;
    for (int i = 0; i < quarters(orientation.x()); i++) {
      turned = new BigDecimal[] {turned[0], turned[2], less(turned[1])};
    }

    for (int i = 0; i < quarters(orientation.y()); i++) {
      turned = new BigDecimal[] {less(turned[2]), turned[1], turned[0]};
    }
    return turned;
  }

  /// The greatest whole number not above the number plus one half, so a half rounds up whatever its
  /// sign. Only here is anything lost.
  private static int rounded(BigDecimal number) {
    return number.add(HALF).setScale(0, RoundingMode.FLOOR).intValueExact();
  }
}
