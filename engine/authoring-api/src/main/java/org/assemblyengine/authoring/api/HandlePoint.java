package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;

/// One point of a handle in a session's state.
///
/// @param handle the name of the handle the point belongs to
/// @param index the point's index within its handle, from 0
/// @param position the absolute position in thousandths of a block
/// @param range the inclusive bounds used to clamp movable axes, or empty for no point-specific
///   bounds
public record HandlePoint(Name handle, int index, Point position, Optional<Range> range) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when a part is null
  /// @throws IllegalArgumentException when the index is below 0
  public HandlePoint {
    Objects.requireNonNull(handle, "a point needs its handle");
    Objects.requireNonNull(position, "a point needs a position");
    Objects.requireNonNull(range, "a point needs a range, empty for none");
    if (index < 0) {
      throw new IllegalArgumentException(
          "a point of the handle " + handle.text() + " has the index " + index + ", below 0");
    }
  }
}
