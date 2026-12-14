package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// An ordered cell outline with an optional last-to-first segment.
public record OverlayOutline(List<Position> points, boolean closed, OverlayStyle style)
    implements OverlayMark {
  /// Copies points and requires at least three vertices.
  public OverlayOutline {
    points = List.copyOf(points);
    Objects.requireNonNull(style, "an outline needs a style");
    if (points.size() < 3) {
      throw new IllegalArgumentException("an outline needs at least three points");
    }
  }
}
