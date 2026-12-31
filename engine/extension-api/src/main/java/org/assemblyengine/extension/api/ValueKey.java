package org.assemblyengine.extension.api;

import java.util.Objects;

/// The identity understood by a reader. The component defines the meaning and representation.
public record ValueKey(String component, Name name, Type type, int version) {
  /// The representation understood by both solvers.
  public enum Type {
    INTEGER,
    POSITIONS
  }

  /// Require a component id and a positive version.
  public ValueKey {
    Objects.requireNonNull(name);
    Objects.requireNonNull(type);
    if (!component.matches("[a-z][a-z0-9_]*+(?:\\.[a-z][a-z0-9_]*+)*+") || version < 1) {
      throw new IllegalArgumentException("Invalid published value identity");
    }
  }

  /// A kind has one slot per defining component and local name.
  public boolean sameName(ValueKey other) {
    return component.equals(other.component) && name.equals(other.name);
  }
}
