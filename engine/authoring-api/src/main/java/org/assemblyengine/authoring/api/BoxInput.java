package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// Two whole-cell corners in collection order, not sorted by coordinate.
public record BoxInput(Position first, Position second) implements GestureInput {
  /// Checks that both submitted corners are present.
  public BoxInput {
    Objects.requireNonNull(first, "first corner");
    Objects.requireNonNull(second, "second corner");
  }
}
