package org.assemblyengine.extension.api.space;

import java.util.Objects;

/// The cells whose x, y and z each lie between the corners' coordinates on that axis, both
/// included.
///
/// @param min the corner with the least coordinate on every axis
/// @param max the corner with the greatest coordinate on every axis
public record Box(Position min, Position max) {
  /// Checks the corners.
  ///
  /// @throws NullPointerException when a corner is null
  /// @throws IllegalArgumentException when `min` exceeds `max` on an axis
  public Box {
    Objects.requireNonNull(min, "a box needs a min");
    Objects.requireNonNull(max, "a box needs a max");
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
      throw new IllegalArgumentException(min + " exceeds " + max + " on an axis");
    }
  }
}
