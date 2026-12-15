package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// An outline through ordered vertices in absolute whole-cell coordinates.
///
/// @param points the vertices in drawing order, with at least three entries
/// @param closed whether to draw a final segment from the last vertex to the first
/// @param style the meaning the client should convey when drawing the outline
public record OverlayOutline(List<Position> points, boolean closed, OverlayStyle style)
    implements OverlayMark {
  /// Copies the vertices in order. Closure is carried by the flag.
  ///
  /// @throws NullPointerException when the list, a vertex or the style is null
  /// @throws IllegalArgumentException when fewer than three vertices are supplied
  public OverlayOutline {
    points = List.copyOf(points);
    Objects.requireNonNull(style, "an outline needs a style");
    if (points.size() < 3) {
      throw new IllegalArgumentException("an outline needs at least three points");
    }
  }
}
