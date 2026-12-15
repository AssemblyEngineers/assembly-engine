package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// Two corners in collection order. Coincident corners describe a selection of one cell.
///
/// @param first the first collected corner in absolute whole-cell coordinates
/// @param second the second collected corner, which may be lower on any axis
public record BoxInput(Position first, Position second) implements GestureInput {
  /// Keeps the two corners in collection order.
  ///
  /// @throws NullPointerException when either corner is null
  public BoxInput {
    Objects.requireNonNull(first, "first corner");
    Objects.requireNonNull(second, "second corner");
  }
}
