package org.assemblyengine.engine.core;

/// A half-open range in one written buffer, measured in code points.
public record SourceRange(Place.Position start, Place.Position end) {
  /// Both positions must be in the same buffer and in reading order.
  public SourceRange {
    if (!start.path().equals(end.path())
        || start.line() > end.line()
        || (start.line() == end.line() && start.column() > end.column())) {
      throw new IllegalArgumentException("Invalid source range");
    }
  }
}
