package org.assemblyengine.extension.api.lowering;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;

/// One part of a sweep's profile, placed beside and above the cells of the sweep's path: the cells
/// of the line of its `across`, moved up by each height from its `up` to its `toUp`, both included.
///
/// @param across how many cells to the right of the path, looking the way a segment runs, which is
///   left of it when negative
/// @param up how many cells above the path its lowest cell is, which is below it when negative
/// @param toUp how many cells above the path its highest cell is
/// @param part what it gives each of those cells
/// @param name the name a slot or a brace finds it by, empty for a section with none
public record Section(long across, long up, long toUp, Part part, Optional<Name> name) {
  /// Checks the part and the name. A top below the bottom is the design's mistake, so the element
  /// gets a finding for it rather than an exception here.
  ///
  /// @throws NullPointerException when the part or the name is null
  public Section {
    Objects.requireNonNull(part, "a section needs a part");
    Objects.requireNonNull(name, "a section needs a name or none");
  }

  /// A section one cell high with no name. A component built against an earlier level links to this
  /// constructor by its descriptor, so it stays beside the canonical one.
  ///
  /// @param across how many cells to the right of the path
  /// @param up how many cells above the path
  /// @param part what it gives each of its cells
  /// @throws NullPointerException when the part is null
  public Section(long across, long up, Part part) {
    this(across, up, up, part, Optional.empty());
  }

  /// A section from one height to another, with no name.
  ///
  /// @param across how many cells to the right of the path
  /// @param fromUp how many cells above the path its lowest cell is
  /// @param toUp how many cells above the path its highest cell is
  /// @param part what it gives each of its cells
  /// @return the section
  /// @throws NullPointerException when the part is null
  public static Section run(long across, long fromUp, long toUp, Part part) {
    return new Section(across, fromUp, toUp, part, Optional.empty());
  }
}
