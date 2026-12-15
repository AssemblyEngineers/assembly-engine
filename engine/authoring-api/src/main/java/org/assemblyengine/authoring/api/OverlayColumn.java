package org.assemblyengine.authoring.api;

import java.util.Objects;

/// A vertical drawing segment in absolute whole-cell coordinates.
///
/// @param x the fixed east-west coordinate
/// @param z the fixed north-south coordinate
/// @param fromY the height of the lower endpoint
/// @param toY the height of the upper endpoint, which may equal the lower endpoint
/// @param style the meaning the client should convey when drawing the column
public record OverlayColumn(long x, long z, long fromY, long toY, OverlayStyle style)
    implements OverlayMark {
  /// Creates a column with ordered endpoints.
  ///
  /// @throws NullPointerException when the style is null
  /// @throws IllegalArgumentException when the lower endpoint exceeds the upper endpoint
  public OverlayColumn {
    Objects.requireNonNull(style, "a column needs a style");
    if (fromY > toY) {
      throw new IllegalArgumentException("a column's bottom must not exceed its top");
    }
  }
}
