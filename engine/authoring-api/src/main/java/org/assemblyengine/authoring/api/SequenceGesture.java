package org.assemblyengine.authoring.api;

/// A gesture that collects an open path or a closed outline in vertex order.
///
/// @param min the least accepted point count, inclusive
/// @param max the greatest accepted point count, inclusive and at most 4096
/// @param closed whether to connect the final point back to the first without adding a point
public record SequenceGesture(int min, int max, boolean closed) implements ToolGesture {
  /// Checks the inclusive bounds and the minimum vertex count for closure.
  public SequenceGesture {
    int least = closed ? 3 : 1;
    if (min < least || max < min || max > 4096) {
      throw new IllegalArgumentException("invalid sequence point counts");
    }
  }
}
