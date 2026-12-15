package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// A line through successive points in absolute whole-cell coordinates.
///
/// @param points the vertices in drawing order, with at least two entries
/// @param style the meaning the client should convey when drawing the line
public record OverlayLine(List<Position> points, OverlayStyle style) implements OverlayMark {
  /// Copies the vertices in order, with any repetitions.
  ///
  /// @throws NullPointerException when the list, a vertex or the style is null
  /// @throws IllegalArgumentException when fewer than two points are supplied
  public OverlayLine {
    points = List.copyOf(points);
    Objects.requireNonNull(style, "a line needs a style");
    if (points.size() < 2) {
      throw new IllegalArgumentException("a line needs at least two points");
    }
  }
}
