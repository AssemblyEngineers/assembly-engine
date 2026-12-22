package org.assemblyengine.authoring.api;

import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// One point of a [LoweredSlot].
///
/// @param at the cell a part element's origin is stamped at
/// @param facing the side the part's own east is turned to
/// @since 0.2.4
public record SlotPoint(Position at, Side facing) {
  /// Requires both values.
  ///
  /// @throws NullPointerException when an argument is null
  public SlotPoint {
    Objects.requireNonNull(at, "a slot point needs its position");
    Objects.requireNonNull(facing, "a slot point needs its facing");
  }
}
