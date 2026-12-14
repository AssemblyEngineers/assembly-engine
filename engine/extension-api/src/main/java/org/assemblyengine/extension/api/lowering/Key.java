package org.assemblyengine.extension.api.lowering;

import java.util.List;
import java.util.Objects;

/// The sections of a sweep's profile at a place along its path. Between two keys whose sections
/// match by name and part, index by index, each section moves from one key's values to the next
/// key's; between two that do not, the profile changes in a step at the later key.
///
/// @param at where along the path the key is
/// @param sections the sections there, in the order they rank and match the next key's
public record Key(Place at, List<Section> sections) {
  /// Checks the place and copies the sections.
  ///
  /// @throws NullPointerException when the place, the list or a section is null
  public Key {
    Objects.requireNonNull(at, "a key needs a place");
    sections = List.copyOf(sections);
  }
}
