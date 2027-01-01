package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;

/// What `ae component add` did: each component the run met, in the order it met them, and each
/// library it stopped locking as it was.
///
/// @param met the components, each added to the lock, replaced in it or already in it
/// @param libraries the libraries replaced or removed, in code point order of their ids
public record ComponentsAdded(List<Met> met, List<LibraryChange> libraries) {
  /// Copies the lists.
  public ComponentsAdded {
    met = List.copyOf(met);
    libraries = List.copyOf(libraries);
  }

  /// A component the run decided.
  public sealed interface Met {
    /// The component id.
    String id();

    /// The component was stored and locked, or was locked and had lost its jar, which is stored
    /// again.
    ///
    /// @param fingerprint the fingerprint of its jar
    record Added(String id, String fingerprint) implements Met {}

    /// The component was locked with another jar, and the lock names the new one now.
    ///
    /// @param from the jar the lock named
    /// @param to the jar the lock names now
    record Replaced(String id, LockedJar from, LockedJar to) implements Met {}

    /// The component was locked already with the jar chosen, and the site holds that jar.
    record Unchanged(String id) implements Met {}
  }

  /// A jar on one side of a replacement.
  ///
  /// @param release the release its manifest gives, or nothing when it gives no valid one or the
  ///   site does not hold the jar
  /// @param fingerprint the fingerprint the lock names it by
  public record LockedJar(Optional<String> release, String fingerprint) {}

  /// A library that followed the component it came with.
  ///
  /// @param id the id the library is locked under
  /// @param from the fingerprint the lock named
  /// @param to the fingerprint the lock names now, or nothing when it names no library under the id
  public record LibraryChange(String id, String from, Optional<String> to) {}
}
