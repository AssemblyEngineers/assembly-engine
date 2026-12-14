package org.assemblyengine.extension.api;

import java.util.Objects;

/// A role a part's content is owned under: its name, its spatial class and its scope. A component
/// gets each of its roles from [Registry#role], which names it after the component.
///
/// @param name the role's name, such as `shapes:frame`
/// @param spatialClass the spatial class the role declares
/// @param scope whether the role is scoped
public record Role(RoleName name, SpatialClass spatialClass, Scope scope) {
  /// Checks the name, the class and the scope.
  ///
  /// @throws NullPointerException when the name, the class or the scope is null
  public Role {
    Objects.requireNonNull(name, "a role needs a name");
    Objects.requireNonNull(spatialClass, "a role needs a spatial class");
    Objects.requireNonNull(scope, "a role needs a scope");
  }
}
