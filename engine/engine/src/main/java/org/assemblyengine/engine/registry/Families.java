package org.assemblyengine.engine.registry;

import java.util.List;

/// The read gave no finding.
///
/// @param families each family of each block pack, in code point order of block ids
public record Families(List<Family> families) {
  /// Copies the families.
  public Families {
    families = List.copyOf(families);
  }
}
