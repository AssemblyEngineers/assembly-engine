package org.assemblyengine.engine.render.asset;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.render.raster.Face;

/// How a scene tile draws a cell's content: its quads, or no drawing at all because a number of its
/// models is out of the range a tile can hold, which refuses every tile that reads the cell.
public sealed interface SceneDrawing permits SceneDrawing.Quads, SceneDrawing.OutOfRange {
  /// A content drawn from models one of which has a number out of range ([ModelNumbers]).
  record OutOfRange() implements SceneDrawing {}

  /// The quads of a content in its cell, before a neighbor hides any, in the order the game draws
  /// them, with the quads each level of detail keeps and the sides of the cell they hide.
  final class Quads implements SceneDrawing {
    // A side of a cell, as an offset of the far end of the cell along an axis, in units.
    private static final int SIDE = 64;

    private final List<SceneQuad> every;
    private final List<SceneQuad> cubeLike;
    private final Set<Face> occludedByEvery;
    private final Set<Face> occludedByCubeLike;

    /// The drawing of these quads, in their order.
    Quads(List<SceneQuad> quads) {
      this.every = List.copyOf(quads);
      this.cubeLike = firstCubeLike(every);
      this.occludedByEvery = occludedSides(every);
      this.occludedByCubeLike = occludedSides(cubeLike);
    }

    /// The quads a level of detail keeps, in order.
    public List<SceneQuad> quads(SceneDetail detail) {
      return switch (detail) {
        case EVERY_QUAD -> every;
        case CUBE_LIKE -> cubeLike;
      };
    }

    /// Whether the cell, drawn at a level of detail, hides a neighbor's face against this side: one
    /// of the quads the detail keeps covers the side and is opaque.
    public boolean occludes(SceneDetail detail, Face side) {
      Set<Face> sides =
          switch (detail) {
            case EVERY_QUAD -> occludedByEvery;
            case CUBE_LIKE -> occludedByCubeLike;
          };
      return sides.contains(side);
    }

    /// The quads of the first element that spans the cell, taking the elements in the order of
    /// their first quads and not of the model, or none when no element spans it.
    private static List<SceneQuad> firstCubeLike(List<SceneQuad> quads) {
      for (SceneQuad quad : quads) {
        if (quad.source().cubeLike()) {
          int element = quad.source().element();
          return quads.stream().filter(other -> other.source().element() == element).toList();
        }
      }
      return List.of();
    }

    /// The sides of the cell that one of these quads covers and is opaque on.
    private static Set<Face> occludedSides(List<SceneQuad> quads) {
      var sides = EnumSet.noneOf(Face.class);
      for (SceneQuad quad : quads) {
        for (Face side : Face.values()) {
          if (quad.opaque() && covers(quad, side)) {
            sides.add(side);
          }
        }
      }
      return sides;
    }

    /// Whether a quad covers a side of its cell: its four vertices all lie in the plane of the
    /// side, and between them reach both ends of the side, or past them, on each of the other two
    /// axes.
    static boolean covers(SceneQuad quad, Face side) {
      int across = axis(side);
      int plane =
          switch (side) {
            case DOWN, NORTH, WEST -> 0;
            case UP, SOUTH, EAST -> SIDE;
          };
      for (int axis = 0; axis < 3; axis++) {
        int least = Integer.MAX_VALUE;
        int most = Integer.MIN_VALUE;
        for (int k = 0; k < 4; k++) {
          least = Math.min(least, quad.number(5 * k + axis));
          most = Math.max(most, quad.number(5 * k + axis));
        }

        boolean reaches =
            axis == across ? least == plane && most == plane : least <= 0 && most >= SIDE;
        if (!reaches) {
          return false;
        }
      }
      return true;
    }

    /// The axis a side looks along: 0 for x, 1 for y, 2 for z.
    private static int axis(Face side) {
      return switch (side) {
        case WEST, EAST -> 0;
        case DOWN, UP -> 1;
        case NORTH, SOUTH -> 2;
      };
    }
  }
}
