package org.assemblyengine.engine.render.raster;

import java.util.Locale;
import java.util.Optional;

/// A side of a box, with the share of its color the engine's light leaves it. The light is the
/// overworld's at time of day 6000, straight overhead, so the shares are the game's own for the six
/// directions: the top is lit in full and the bottom the least. The constants are in the order of
/// the game's face index, which breaks a tie in [#nearest].
public enum Face {
  /// The face toward negative y.
  DOWN(50, 0, -1, 0),
  /// The face toward positive y.
  UP(100, 0, 1, 0),
  /// The face toward negative z.
  NORTH(80, 0, 0, -1),
  /// The face toward positive z.
  SOUTH(80, 0, 0, 1),
  /// The face toward negative x.
  WEST(60, -1, 0, 0),
  /// The face toward positive x.
  EAST(60, 1, 0, 0);

  private static final int PERCENT = 100;

  private final int share;
  private final int x;
  private final int y;
  private final int z;

  /// A side with its share of the light and the unit direction it looks toward.
  Face(int share, int x, int y, int z) {
    this.share = share;
    this.x = x;
    this.y = y;
    this.z = z;
  }

  /// The side a model names a face by, such as `north`, or nothing for any other name.
  public static Optional<Face> named(String name) {
    for (Face face : values()) {
      if (face.name().toLowerCase(Locale.ROOT).equals(name)) {
        return Optional.of(face);
      }
    }

    return Optional.empty();
  }

  /// The unit direction the side looks toward.
  public Pose.Vec direction() {
    return new Pose.Vec(x, y, z);
  }

  /// The side that looks most nearly along a direction, the first of the six in the game's order
  /// when two look equally near. A face of a model is given the side of its direction turned only
  /// by quarters, where no two sides look equally near, and a face turned exactly 45 degrees takes
  /// the side the game's float arithmetic gives it (`GameSides`).
  public static Face nearest(Pose.Vec direction) {
    Face best = DOWN;
    double bestDot = Double.NEGATIVE_INFINITY;

    for (Face face : values()) {
      double dot = face.x * direction.x() + face.y * direction.y() + face.z * direction.z();
      if (dot > bestDot) {
        best = face;
        bestDot = dot;
      }
    }

    return best;
  }

  /// The color as this face shows it, each of red, green and blue scaled by the share and rounded
  /// down.
  int shade(int rgb) {
    int red = ((rgb >> 16) & 0xFF) * share / PERCENT;
    int green = ((rgb >> 8) & 0xFF) * share / PERCENT;
    int blue = (rgb & 0xFF) * share / PERCENT;

    return (red << 16) | (green << 8) | blue;
  }
}
