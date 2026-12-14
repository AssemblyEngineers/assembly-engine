package org.assemblyengine.extension.api.lowering;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;

/// A named place along a sweep's path, which the part elements whose `slot` holds its name bind to.
/// A slot that follows a section of its sweep is placed from that section's place at each station,
/// so it moves with the section.
///
/// @param name the slot's name
/// @param across how many cells to the right of the path, or of the section it follows, looking the
///   way a segment runs, which is left of it when negative
/// @param up how many cells above the path, or above the section it follows, which is below it when
///   negative
/// @param every how many cells of the path from one point of the slot to the next, at least 1
/// @param follows the name of the section it follows, empty for a slot beside the path
public record Slot(Name name, long across, long up, long every, Optional<Name> follows) {
  /// Checks the name, the spacing and the section followed.
  ///
  /// @throws NullPointerException when the name or the section followed is null
  /// @throws IllegalArgumentException when `every` is below 1
  public Slot {
    Objects.requireNonNull(name, "a slot needs a name");
    Objects.requireNonNull(follows, "a slot needs a section to follow or none");
    if (every < 1) {
      throw new IllegalArgumentException("a slot's points are every 1 or more cells, not " + every);
    }
  }

  /// A slot beside the path, which follows no section. A component built against an earlier level
  /// links to this constructor by its descriptor, so it stays beside the canonical one.
  ///
  /// @param name the slot's name
  /// @param across how many cells to the right of the path
  /// @param up how many cells above the path
  /// @param every how many cells of the path from one point of the slot to the next, at least 1
  /// @throws NullPointerException when the name is null
  /// @throws IllegalArgumentException when `every` is below 1
  public Slot(Name name, long across, long up, long every) {
    this(name, across, up, every, Optional.empty());
  }
}
