package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Whole-cell positions in collection order, with no implicit point for closure.
public record SequenceInput(List<Position> points) implements GestureInput {
  /// Copies the positions without sorting or dropping repeats.
  public SequenceInput {
    points = List.copyOf(points);
  }
}
