package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// An ordered element selection with accepted kinds and inclusive count bounds. A new session
/// starts with an empty selection even if the minimum is positive. The minimum applies when a
/// client submits a replacement selection.
///
/// @param name the control name, unique among the tool's picks
/// @param kinds the accepted element kinds, at least one and each listed once
/// @param min the smallest submitted count. Zero allows the client to clear the selection.
/// @param max the largest submitted count, at most 64
public record Pick(Name name, List<Name> kinds, int min, int max) {
  /// Copies the kinds in the supplied order.
  ///
  /// @throws NullPointerException when the name, the list or a kind is null
  /// @throws IllegalArgumentException when no kind is listed, a kind repeats or the bounds are
  ///   outside 0 through 64 or reversed
  public Pick {
    Objects.requireNonNull(name, "a pick needs a name");
    kinds = List.copyOf(kinds);
    Checks.kinds(kinds, "a pick");
    if (min < 0 || max > 64 || min > max) {
      throw new IllegalArgumentException("pick counts must be ordered within 0 to 64");
    }
  }
}
