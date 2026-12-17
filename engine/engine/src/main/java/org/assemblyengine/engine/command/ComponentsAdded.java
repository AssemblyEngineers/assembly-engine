package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae component add` did: each component the run met, in the order it met them.
///
/// @param met the components, each added to the lock or already in it
public record ComponentsAdded(List<Met> met) {
  /// Copies the list.
  public ComponentsAdded {
    met = List.copyOf(met);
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

    /// The component was locked already with the jar chosen, and the site holds that jar.
    record Unchanged(String id) implements Met {}
  }
}
