package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// Connected line segments in ordered cell coordinates.
public record OverlayLine(List<Position> points, OverlayStyle style) implements OverlayMark {
  /// Copies points and requires at least one segment.
  public OverlayLine {
    points = List.copyOf(points);
    Objects.requireNonNull(style, "a line needs a style");
    if (points.size() < 2) {
      throw new IllegalArgumentException("a line needs at least two points");
    }
  }
}
