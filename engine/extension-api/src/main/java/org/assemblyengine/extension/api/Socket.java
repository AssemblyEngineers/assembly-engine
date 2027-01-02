package org.assemblyengine.extension.api;

import java.util.Objects;

/// A socket identified by its owner and local name. The registry checks that all declarations for
/// that identity use the same public, non-sealed interface exported by the owner.
///
/// @param <T> the interface offered implementations must implement
/// @param component the owner's full ID from `component.json`
/// @param name the local socket name
/// @param type the owner's interface class literal
/// @since 0.5.38
public record Socket<T>(String component, Name name, Class<T> type) {
  /// Checks the component ID and requires a name and a type.
  ///
  /// @throws NullPointerException when any argument is null
  /// @throws IllegalArgumentException when the component ID is invalid
  public Socket {
    Objects.requireNonNull(component, "a socket needs a component");
    Objects.requireNonNull(name, "a socket needs a name");
    Objects.requireNonNull(type, "a socket needs a type");
    if (!ComponentIds.valid(component)) {
      throw new IllegalArgumentException("a socket needs a valid component id");
    }
  }
}
