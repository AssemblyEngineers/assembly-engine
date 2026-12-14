package org.assemblyengine.authoring.api;

import java.util.Objects;

/// A vertical drawing segment in signed cell coordinates.
public record OverlayColumn(long x, long z, long fromY, long toY, OverlayStyle style)
    implements OverlayMark {
  /// Rejects a reversed column or an absent style.
  public OverlayColumn {
    Objects.requireNonNull(style, "a column needs a style");
    if (fromY > toY) {
      throw new IllegalArgumentException("a column's bottom must not exceed its top");
    }
  }
}
