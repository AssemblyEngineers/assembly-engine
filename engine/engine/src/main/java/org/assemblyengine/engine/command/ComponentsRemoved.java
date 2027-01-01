package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae component remove` did, and what it left for the person to see or to delete.
///
/// @param removed the components the lock no longer names, in code point order of their ids
/// @param libraries the libraries that left the lock with them, in code point order of their ids
/// @param withdrawn the built elements those libraries declare, whose blocks stay in the world, by
///   their names in the assembly and in code point order
/// @param left the solved files and private stores of the components that stay, as paths relative
///   to the world, in code point order
public record ComponentsRemoved(
    List<Removed> removed,
    List<ComponentsAdded.LibraryChange> libraries,
    List<String> withdrawn,
    List<String> left) {
  /// Copies the lists.
  public ComponentsRemoved {
    removed = List.copyOf(removed);
    libraries = List.copyOf(libraries);
    withdrawn = List.copyOf(withdrawn);
    left = List.copyOf(left);
  }

  /// A component the lock no longer names.
  ///
  /// @param jar the jar the lock named for it
  public record Removed(String id, ComponentsAdded.LockedJar jar) {}
}
