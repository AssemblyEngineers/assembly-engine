package org.assemblyengine.authoring.api;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// The submitted vertices of a [SequenceGesture]. The gesture declaration carries closure and count
/// limits. The engine checks the count before invoking the session.
///
/// @param points the absolute whole-cell positions in collection order, including repeats
public record SequenceInput(List<Position> points) implements GestureInput {
  /// Copies the vertices as supplied, with no implicit point for closure.
  ///
  /// @throws NullPointerException when the list or a position is null
  public SequenceInput {
    points = List.copyOf(points);
  }
}
