package org.assemblyengine.authoring.api;

import java.util.List;

/// The points of one slot, where a plan stamps the parts of an element bound to it.
///
/// @param outside whether a plan refuses a part element bound to the slot because the slot leaves
///   the assembly's bounds, which leaves it with no points. The sweep itself stands. On a walked
///   path a point has to lie outside. On a segmented path, or for a slot that follows a section,
///   any cell the slot passes does, even one between two points.
/// @param points the points in the order of the sweep's path
/// @since 0.2.4
public record LoweredSlot(boolean outside, List<SlotPoint> points) {
  /// Copies the points.
  ///
  /// @throws NullPointerException when the list is null or holds null
  /// @throws IllegalArgumentException when a slot outside the assembly's bounds has points
  public LoweredSlot {
    points = List.copyOf(points);
    if (outside && !points.isEmpty()) {
      throw new IllegalArgumentException("a slot outside the assembly's bounds has no points");
    }
  }
}
