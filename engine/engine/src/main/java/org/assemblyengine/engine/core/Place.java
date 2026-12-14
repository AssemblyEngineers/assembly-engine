package org.assemblyengine.engine.core;

/// Where a finding is: nowhere, a whole file, or a line and column in a file. A path is relative to
/// the site directory and uses `/` separators.
public sealed interface Place {
  /// The place of a finding that belongs to no file, such as a usage error.
  Place NONE = new None();

  /// No place.
  record None() implements Place {}

  /// A whole file.
  record WholeFile(String path) implements Place {}

  /// A line and column in a file, counted from 1. The column counts code points.
  record Position(String path, int line, int column) implements Place {
    /// Checks that the line and column count from 1.
    public Position {
      if (line < 1 || column < 1) {
        throw new EngineFault("position-counts-from-one", "line " + line + ", column " + column);
      }
    }
  }
}
