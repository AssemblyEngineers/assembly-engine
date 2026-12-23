package org.assemblyengine.engine.editor;

import org.assemblyengine.canonical.json.JsonArray;

/// What showing a section of a kit's text gives: the blocks of its grid, or why there are none.
public sealed interface KitSection {
  /// The section's grid as a plan would place it.
  ///
  /// @param rows the rows from the top down, each from left to right, a null for each empty cell
  ///   and an object with `block` and `properties` for each other
  record Shown(JsonArray rows) implements KitSection {}

  /// The text has a finding, so it is no kit to show.
  record UnreadableKit() implements KitSection {}

  /// The kit has no section of the requested name.
  record UnknownSection(String section) implements KitSection {}
}
