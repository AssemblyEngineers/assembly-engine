package org.assemblyengine.authoring.api;

/// A gesture that collects the vertices of an open path or closed outline. The session receives a
/// [SequenceInput] with only the collected vertices.
///
/// @param min the least accepted point count, at least one for an open path or three for a closed
///   outline
/// @param max the greatest accepted point count, inclusive and at most 4096
/// @param closed whether to connect the final point back to the first without counting that
///   connection as another vertex
public record SequenceGesture(int min, int max, boolean closed) implements ToolGesture {
  /// Checks the bounds for the selected shape.
  ///
  /// @throws IllegalArgumentException when the minimum is too small for the shape, the maximum is
  ///   less than the minimum or the maximum exceeds 4,096
  public SequenceGesture {
    int least = closed ? 3 : 1;
    if (min < least || max < min || max > 4096) {
      throw new IllegalArgumentException("invalid sequence point counts");
    }
  }
}
