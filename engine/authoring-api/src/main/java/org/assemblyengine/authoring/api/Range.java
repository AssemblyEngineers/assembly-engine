package org.assemblyengine.authoring.api;

import java.util.Objects;

/// The least and the greatest position a point of a handle may take on each axis, both included.
///
/// @param min the least coordinate on every axis
/// @param max the greatest coordinate on every axis
public record Range(Point min, Point max) {
  /// Checks the two ends.
  ///
  /// @throws NullPointerException when an end is null
  /// @throws IllegalArgumentException when `min` is above `max` on an axis
  public Range {
    Objects.requireNonNull(min, "a range needs a min");
    Objects.requireNonNull(max, "a range needs a max");
    if (min.x() > max.x() || min.y() > max.y() || min.z() > max.z()) {
      throw new IllegalArgumentException(min + " is above " + max + " on an axis");
    }
  }
}
