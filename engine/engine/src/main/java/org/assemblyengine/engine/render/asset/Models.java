package org.assemblyengine.engine.render.asset;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.assemblyengine.engine.render.raster.Drawing;
import org.assemblyengine.engine.render.raster.Face;
import org.assemblyengine.engine.render.raster.Pose;
import org.assemblyengine.engine.render.raster.Texture;

/// Turns the models a block state selects into the rectangles of a [Drawing]: each face of each
/// element becomes a rectangle in the cell, turned by the element's `rotation` and then by the
/// variant's `x` and `y` about the middle of the cell, with the texture position of each point of
/// it fixed by the face's `uv` and `rotation` and by `uvlock`. Every number of a model is converted
/// to a `double` before any arithmetic, and held within 2^20 sixteenths, so a number that
/// `BigDecimal` could not add or multiply (a scale near the limit of an `int`) still draws.
///
/// The arithmetic is `double` with `StrictMath` for the functions that are not exact, so a model
/// gives the same rectangles on every platform; only the rectangles leave this class.
final class Models {
  // A model coordinate or angle beyond this is taken as this: far outside any cell, which clips
  // what is drawn, and small enough that the arithmetic below stays exact to well under a pixel.
  private static final double LIMIT = 1 << 20;
  private static final double SIXTEENTH = 1.0 / 16;
  private static final int FULL = 16;
  // A rectangle whose edge is shorter than this, in cells, cannot be hit and is not drawn.
  private static final double MIN_EDGE_SQUARED = 1e-18;
  private static final Pose.Vec MIDDLE = new Pose.Vec(8, 8, 8);
  private static final Orientation UNTURNED = new Orientation(0, 0, false);
  private static final double QUARTER_DEGREES = 90.0;
  private static final double RESCALE_LIMIT = 45.0;

  private Models() {}

  /// The texture a face shows: that of its archive entry, with the block color of its `tintindex`
  /// multiplied into it when it has one.
  @FunctionalInterface
  interface Textures {
    /// The texture of a face whose texture is this archive entry and whose `tintindex` is this.
    Texture of(String entry, int tintindex);
  }

  /// The cell drawn from the models, with its rectangles in the order the game draws them: the
  /// rectangles of each cull group in turn, and within a group those of each selected model in
  /// selection order, and within a model those of each element in order. The order decides which of
  /// two rectangles at one distance shows.
  ///
  /// @param textures the texture of each face, by its archive entry and its `tintindex`
  static Drawing draw(List<SelectedModel> models, Textures textures) {
    var culled = new EnumMap<Face, List<Drawing.Quad>>(Face.class);
    for (Face side : Face.values()) {
      culled.put(side, new ArrayList<>());
    }
    var uncullable = new ArrayList<Drawing.Quad>();

    for (SelectedModel model : models) {
      Orientation orientation = model.orientation();
      // The game's x and y turn the model the other way round from a right-handed turn, so a
      // variant `y` of 90 takes north to east.
      Turn variant =
          Turn.about("x", -(double) orientation.x())
              .then(Turn.about("y", -(double) orientation.y()))
              .around(MIDDLE);
      for (ModelElement element : model.elements()) {
        for (Placed placed : rectangles(element, variant, orientation, textures)) {
          placed.group().map(culled::get).orElse(uncullable).add(placed.quad());
        }
      }
    }

    // An `EnumMap` iterates in the order of the sides, which is the order the game draws the
    // groups.
    var quads = new ArrayList<Drawing.Quad>();
    culled.values().forEach(quads::addAll);
    quads.addAll(uncullable);
    return new Drawing(quads, false);
  }

  /// A rectangle with the cull group it is drawn in: the side of its face's `cullface` once the
  /// variant turns it, or none when the face has no `cullface`.
  private record Placed(Optional<Face> group, Drawing.Quad quad) {}

  /// The group a face with this `cullface` is drawn in: the side the variant's turn takes the named
  /// side to, as the game's `Direction.rotate` finds it for the model's rotation, or none when the
  /// `cullface` names no side.
  private static Optional<Face> cullGroup(String cullface, Turn variant) {
    return Face.named(cullface).map(side -> Face.nearest(variant.direction(side.direction())));
  }

  /// A cell drawn as a fallback: the six faces of a unit cube in one color.
  static Drawing fallbackCube(int rgb) {
    Texture texture = Texture.solid(rgb);
    var faces = new LinkedHashMap<String, ModelElement.Face>();
    for (Face side : Face.values()) {
      faces.put(
          side.name().toLowerCase(Locale.ROOT),
          new ModelElement.Face("", "", List.of(), "", 0, -1));
    }
    var zero = List.of(new AssetJson.Num("0"), new AssetJson.Num("0"), new AssetJson.Num("0"));
    var full = new AssetJson.Num(Integer.toString(FULL));
    var element =
        new ModelElement(
            zero, List.of(full, full, full), true, new ModelElement.None(), faces, true);

    var quads =
        rectangles(element, Turn.NONE, UNTURNED, (_, _) -> texture).stream()
            .map(Placed::quad)
            .toList();
    return new Drawing(quads, true);
  }

  /// A number of a model as a `double`, held to the limit.
  static double number(AssetJson.Num value) {
    return Math.max(-LIMIT, Math.min(LIMIT, value.doubleValue()));
  }

  private static Pose.Vec point(List<AssetJson.Num> numbers) {
    return new Pose.Vec(number(numbers.get(0)), number(numbers.get(1)), number(numbers.get(2)));
  }

  /// What every face of one element shares when it becomes a rectangle.
  ///
  /// @param from the corner of the box with the smallest coordinates, in sixteenths
  /// @param to the opposite corner
  /// @param shade the element's `shade`, which each rectangle keeps for the rasterizer
  /// @param turn the element's own turn and then the variant's
  /// @param variant the variant's turn alone, which is all `uvlock` reads
  /// @param uvlock whether the variant locks the textures to the world
  /// @param textures the texture of each face
  private record Mounting(
      Pose.Vec from,
      Pose.Vec to,
      boolean shade,
      Turn turn,
      Turn variant,
      boolean uvlock,
      Textures textures) {}

  /// The rectangles of an element's faces, in the order of the sides, which is the order the game
  /// bakes them in whatever order the file gives.
  private static List<Placed> rectangles(
      ModelElement element, Turn variant, Orientation orientation, Textures textures) {
    var mounting =
        new Mounting(
            point(element.from()),
            point(element.to()),
            element.shade(),
            elementTurn(element.rotation()).then(variant),
            variant,
            orientation.uvlock(),
            textures);
    Turn sides = sideTurn(element.rotation()).then(variant);
    Optional<GameSides> game = GameSides.of(element, orientation);
    var placed = new ArrayList<Placed>();

    for (Face side : Face.values()) {
      ModelElement.Face face = element.faces().get(side.name().toLowerCase(Locale.ROOT));
      if (face == null) {
        continue;
      }
      Face light =
          game.map(rules -> rules.side(side)).orElseGet(() -> lightSide(side, mounting, sides));
      rectangle(side, light, face, mounting)
          .ifPresent(quad -> placed.add(new Placed(cullGroup(face.cullface(), variant), quad)));
    }

    return placed;
  }

  /// The turn that gives each face of an element the side it takes its light from where the game's
  /// arithmetic ([GameSides]) does not decide it: the element's own turn with its angle taken to
  /// the nearest multiple of 90 degrees, so a face takes the side it looks most nearly toward. An
  /// angle a model may have, other than 45 and -45, is far from a tie and takes no turn. The origin
  /// and `rescale` turn no face, since `rescale` scales both axes across the turn alike, so they
  /// are left out.
  private static Turn sideTurn(ModelElement.Rotation rotation) {
    return switch (rotation) {
      case ModelElement.None _ -> Turn.NONE;
      case ModelElement.About about -> {
        double angle = number(about.angle());
        // Rounding the size of the angle half up.
        long quarters = Math.round(Math.abs(angle) / QUARTER_DEGREES);
        double rounded = Math.copySign(quarters * QUARTER_DEGREES, angle);
        yield Turn.about(about.axis().toLowerCase(Locale.ROOT), rounded);
      }
    };
  }

  /// The turn of an element's own `rotation` about its origin. With `rescale` the two axes across
  /// the turn are scaled by one over the cosine of the angle, taken as at most 45 degrees.
  private static Turn elementTurn(ModelElement.Rotation rotation) {
    return switch (rotation) {
      case ModelElement.None _ -> Turn.NONE;
      case ModelElement.About about -> {
        String axis = about.axis().toLowerCase(Locale.ROOT);
        double angle = number(about.angle());
        Turn turn = Turn.about(axis, angle);
        if (about.rescale()) {
          turn = turn.scaled(rescale(axis, angle));
        }
        yield turn.around(point(about.origin()));
      }
    };
  }

  /// The scale `rescale` gives each axis: 1 along the axis of the turn and one over the cosine of
  /// the angle across it.
  private static Pose.Vec rescale(String axis, double angle) {
    double folded = ((angle + 180) % 360 + 360) % 360 - 180;
    double limited = Math.max(-RESCALE_LIMIT, Math.min(RESCALE_LIMIT, folded));
    double across = 1 / StrictMath.cos(StrictMath.toRadians(limited));
    return switch (axis) {
      case "x" -> new Pose.Vec(1, across, across);
      case "y" -> new Pose.Vec(across, 1, across);
      case "z" -> new Pose.Vec(across, across, 1);
      default -> new Pose.Vec(1, 1, 1);
    };
  }

  /// A face of a box before any turn: its top left corner as seen from outside, and the edges that
  /// run right and down from it, in sixteenths.
  private record Edges(Pose.Vec corner, Pose.Vec across, Pose.Vec down) {}

  /// The corner and edges of the face of a side on the box from `from` to `to`, each taken as the
  /// model gives it, as the game's `FaceBakery.setupShape` does: a `from` past its `to` on an axis
  /// moves the face to the other plane of that axis, and a face across one such axis looks the
  /// other way. Seen from outside, the edges run right and down, which is the way a texture's own
  /// width and height run.
  private static Edges edges(Face side, Pose.Vec from, Pose.Vec to) {
    double dx = to.x() - from.x();
    double dy = to.y() - from.y();
    double dz = to.z() - from.z();
    return switch (side) {
      case DOWN ->
          new Edges(
              new Pose.Vec(from.x(), from.y(), to.z()),
              new Pose.Vec(dx, 0, 0),
              new Pose.Vec(0, 0, -dz));
      case UP ->
          new Edges(
              new Pose.Vec(from.x(), to.y(), from.z()),
              new Pose.Vec(dx, 0, 0),
              new Pose.Vec(0, 0, dz));
      case NORTH ->
          new Edges(
              new Pose.Vec(to.x(), to.y(), from.z()),
              new Pose.Vec(-dx, 0, 0),
              new Pose.Vec(0, -dy, 0));
      case SOUTH ->
          new Edges(
              new Pose.Vec(from.x(), to.y(), to.z()),
              new Pose.Vec(dx, 0, 0),
              new Pose.Vec(0, -dy, 0));
      case WEST ->
          new Edges(
              new Pose.Vec(from.x(), to.y(), from.z()),
              new Pose.Vec(0, 0, dz),
              new Pose.Vec(0, -dy, 0));
      case EAST ->
          new Edges(
              new Pose.Vec(to.x(), to.y(), to.z()),
              new Pose.Vec(0, 0, -dz),
              new Pose.Vec(0, -dy, 0));
    };
  }

  /// The part of a texture a face shows, in sixteenths. The corners are in the model's own order,
  /// so a right that is less than the left runs the texture backward on that axis.
  private record Uv(double left, double top, double right, double bottom) {}

  /// The part of the texture a face shows when the model gives no `uv`, as the game takes it: the
  /// face's own place in the block, so a face half the block's width shows half the texture. Like
  /// the corners, it reads `from` and `to` as they stand.
  private static Uv defaultUv(Face side, Pose.Vec from, Pose.Vec to) {
    return switch (side) {
      case DOWN -> new Uv(from.x(), FULL - to.z(), to.x(), FULL - from.z());
      case UP -> new Uv(from.x(), from.z(), to.x(), to.z());
      case NORTH -> new Uv(FULL - to.x(), FULL - to.y(), FULL - from.x(), FULL - from.y());
      case SOUTH -> new Uv(from.x(), FULL - to.y(), to.x(), FULL - from.y());
      case WEST -> new Uv(from.z(), FULL - to.y(), to.z(), FULL - from.y());
      case EAST -> new Uv(FULL - to.z(), FULL - to.y(), FULL - from.z(), FULL - from.y());
    };
  }

  /// The side a face takes its light from: the game's, where the element is turned 45 degrees
  /// ([GameSides]), and otherwise the side nearest the face's direction once turned.
  ///
  /// @param sides the turn of [#sideTurn] and then the variant's
  private static Face lightSide(Face named, Mounting mounting, Turn sides) {
    // The side is not read from the rectangle's normal: its parts that tie differ only in
    // the last bits of the sine and cosine. Turned by quarters, the unturned face's
    // direction stays exact and ties with no other side.
    Edges edges = edges(named, mounting.from(), mounting.to());
    Pose.Vec facing = edges.down().cross(edges.across());
    return Face.nearest(sides.direction(facing));
  }

  /// One face as a rectangle, or nothing when its edges are too short to be hit.
  ///
  /// @param light the side the face takes its light from
  private static Optional<Drawing.Quad> rectangle(
      Face named, Face light, ModelElement.Face face, Mounting mounting) {
    Pose.Vec from = mounting.from();
    Pose.Vec to = mounting.to();
    Turn turn = mounting.turn();
    Edges edges = edges(named, from, to);
    Pose.Vec corner = turn.point(edges.corner()).times(SIXTEENTH);
    Pose.Vec across = turn.direction(edges.across()).times(SIXTEENTH);
    Pose.Vec down = turn.direction(edges.down()).times(SIXTEENTH);
    double acrossSquared = across.dot(across);
    double downSquared = down.dot(down);
    // The edges are at right angles: a turn and a scaling along the axes keep them so.
    Pose.Vec cross = across.cross(down);
    if (acrossSquared < MIN_EDGE_SQUARED
        || downSquared < MIN_EDGE_SQUARED
        || cross.dot(cross) < MIN_EDGE_SQUARED * MIN_EDGE_SQUARED) {
      return Optional.empty();
    }

    // Seen from outside, right then down runs away from the viewer, so the face looks the other
    // way.
    Pose.Vec normal = cross.times(-1 / StrictMath.sqrt(cross.dot(cross)));
    Drawing.Affine alongAcross = along(across, acrossSquared, corner);
    Drawing.Affine alongDown = along(down, downSquared, corner);
    // The face's own turn of its texture, in quarters clockwise; a `rotation` that is not a
    // multiple of 90 takes the multiple below it.
    int quarters = Math.floorMod(face.rotation(), 360) / (int) QUARTER_DEGREES;
    Uv uv = face.uv().isEmpty() ? defaultUv(named, from, to) : explicitUv(face);
    if (mounting.uvlock()) {
      // The game replaces the face's uv and rotation before it bakes the face, and bakes the
      // locked face the way it bakes any other.
      Turn lock = lock(named, mounting.variant());
      uv = lockedUv(uv, lock);
      quarters = lockedQuarters(quarters, lock);
    }

    Where where = turned(alongAcross, alongDown, quarters);
    // The texture is 16 units wide and high in a model's own measure, whatever its pixels.
    Drawing.Affine u =
        where.s().times((uv.right() - uv.left()) * SIXTEENTH).plus(uv.left() * SIXTEENTH);
    Drawing.Affine v =
        where.t().times((uv.bottom() - uv.top()) * SIXTEENTH).plus(uv.top() * SIXTEENTH);
    Texture texture = mounting.textures().of(face.texture(), face.tintindex());
    return Optional.of(
        new Drawing.Quad(
            light,
            mounting.shade(),
            normal,
            normal.dot(corner),
            alongAcross,
            alongDown,
            u,
            v,
            texture));
  }

  /// The four numbers of a face's `uv`, held to the limit: left, top, right and bottom.
  private static Uv explicitUv(ModelElement.Face face) {
    List<AssetJson.Num> numbers = face.uv();
    return new Uv(
        number(numbers.get(0)),
        number(numbers.get(1)),
        number(numbers.get(2)),
        number(numbers.get(3)));
  }

  /// The position along an edge of the rectangle, 0 at its corner and 1 at the edge's far end.
  private static Drawing.Affine along(Pose.Vec edge, double squared, Pose.Vec corner) {
    Pose.Vec gradient = edge.times(1 / squared);
    return new Drawing.Affine(gradient.x(), gradient.y(), gradient.z(), -corner.dot(gradient));
  }

  /// A position on a face from the left and from the top, each from 0 to 1, in the image's own
  /// terms after the image is turned.
  private record Where(Drawing.Affine s, Drawing.Affine t) {}

  /// The position in the texture's image of a point of the face, when the image is turned the given
  /// quarters clockwise on it: at 1 the image's left edge runs along the face's top, so the face's
  /// top left shows the image's bottom left.
  private static Where turned(Drawing.Affine across, Drawing.Affine down, int quarters) {
    return switch (quarters) {
      case 0 -> new Where(across, down);
      case 1 -> new Where(down, flipped(across));
      case 2 -> new Where(flipped(across), flipped(down));
      default -> new Where(flipped(down), across);
    };
  }

  private static Drawing.Affine flipped(Drawing.Affine position) {
    return position.times(-1).plus(1);
  }

  /// How `uvlock` moves a position of the texture of the face named for a side, as the game's
  /// `BlockMath.getUVLockTransform` makes it: the position is taken as one of the texture of the
  /// side the variant's turn takes the named side to, as an unturned model shows that side, and is
  /// turned back by the variant onto the named side, where it is read as that side shows its
  /// texture. Only the variant's `x` and `y` decide it, never the element's own `rotation`. A
  /// position is left to right and top to bottom, in the plane of the texture.
  private static Turn lock(Face named, Turn variant) {
    Face now = Face.nearest(variant.direction(named.direction()));
    return fromSouth(now).then(variant.inverse()).then(fromSouth(named).inverse());
  }

  /// The turn that takes the south side to the given one, by which the game reads a texture on
  /// every side as the south side shows it (`BlockMath.VANILLA_UV_TRANSFORM_LOCAL_TO_GLOBAL`).
  private static Turn fromSouth(Face side) {
    return switch (side) {
      case SOUTH -> Turn.NONE;
      case EAST -> Turn.about("y", QUARTER_DEGREES);
      case WEST -> Turn.about("y", -QUARTER_DEGREES);
      case NORTH -> Turn.about("y", 2 * QUARTER_DEGREES);
      case UP -> Turn.about("x", -QUARTER_DEGREES);
      case DOWN -> Turn.about("x", QUARTER_DEGREES);
    };
  }

  /// A face's `uv` under `uvlock`, as the game's `FaceBakery.recomputeUVs` makes it: both corners
  /// move by the lock about the texture's middle, and then each axis of the new rectangle runs the
  /// way that axis of the `uv` ran. So a `uv` that runs backward on one axis is not turned as a
  /// whole when the lock turns it a quarter.
  private static Uv lockedUv(Uv uv, Turn lock) {
    Pose.Vec first = lockedPosition(lock, uv.left(), uv.top());
    Pose.Vec second = lockedPosition(lock, uv.right(), uv.bottom());
    boolean leftStays = Math.signum(uv.right() - uv.left()) == Math.signum(second.x() - first.x());
    boolean topStays = Math.signum(uv.bottom() - uv.top()) == Math.signum(second.y() - first.y());
    return new Uv(
        leftStays ? first.x() : second.x(),
        topStays ? first.y() : second.y(),
        leftStays ? second.x() : first.x(),
        topStays ? second.y() : first.y());
  }

  /// A position of the texture in sixteenths, moved by the lock about the texture's middle
  /// (`BlockMath.blockCenterToCorner`). The lock keeps the plane of the texture, so the depth the
  /// game gives the point moves nothing in it.
  private static Pose.Vec lockedPosition(Turn lock, double left, double top) {
    double middle = FULL / 2.0;
    Pose.Vec moved = lock.direction(new Pose.Vec(left - middle, top - middle, 0));
    return new Pose.Vec(moved.x() + middle, moved.y() + middle, 0);
  }

  /// A face's quarters under `uvlock`, as the game's `FaceBakery.recomputeUVs` makes them: the
  /// direction of its rotation in the plane of the texture is moved by the lock, and the quarters
  /// are the negative of that direction's angle (`-atan2`). So at no turn a `rotation` of 90 under
  /// `uvlock` is one of 270.
  private static int lockedQuarters(int quarters, Turn lock) {
    Pose.Vec rotation =
        lock.direction(
            Turn.about("z", quarters * QUARTER_DEGREES).direction(new Pose.Vec(1, 0, 0)));
    double degrees = StrictMath.toDegrees(StrictMath.atan2(rotation.y(), rotation.x()));
    return Math.floorMod(-Math.round(degrees / QUARTER_DEGREES), 4);
  }
}
