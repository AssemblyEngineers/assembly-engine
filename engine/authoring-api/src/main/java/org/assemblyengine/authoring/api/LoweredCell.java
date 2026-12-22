package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// What one cell of a [Lowered] holds.
///
/// @param state the block with every property it has, before a plan predicts connections, posts or
///   liquids from the cells around it
/// @param part the part that won the cell, as its form turned it, or empty for a cell cleared to
///   air. Its content holds the properties the solver gave it, and in a part a form turned, the
///   directional properties the turn read from the registry.
/// @since 0.2.4
public record LoweredCell(BlockState state, Optional<Part> part) {
  /// Requires both values.
  ///
  /// @throws NullPointerException when an argument is null
  public LoweredCell {
    Objects.requireNonNull(state, "a lowered cell needs its state");
    Objects.requireNonNull(part, "a lowered cell needs its part option");
  }
}
