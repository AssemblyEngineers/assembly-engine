package org.assemblyengine.extension.api;

import java.util.Objects;

/// The identity understood by a reader. The component defines the meaning and representation.
/// Requires extension API 0.5.35.
///
/// @param component the defining component's full ID
/// @param name the local value name
/// @param type the exact representation
/// @param version the positive version of the meaning and representation
/// @since 0.5.35
public record ValueKey(String component, Name name, Type type, int version) {
  /// The representation understood by both solvers.
  ///
  /// @since 0.5.35
  public enum Type {
    /// A signed 64-bit integer.
    INTEGER,
    /// A set of positions in y, z, x order.
    POSITIONS
  }

  /// Require a component id and a positive version.
  ///
  /// @since 0.5.35
  public ValueKey {
    Objects.requireNonNull(name);
    Objects.requireNonNull(type);
    if (!component.matches("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+") || version < 1) {
      throw new IllegalArgumentException("Invalid published value identity");
    }
  }

  /// A kind has one slot per defining component and local name.
  ///
  /// @param other the key to compare
  /// @return whether the defining component and local name match
  /// @since 0.5.35
  public boolean sameName(ValueKey other) {
    return component.equals(other.component) && name.equals(other.name);
  }
}
