package org.assemblyengine.extension.api;

import java.util.Objects;

/// A role as a component declares it to [Registry#role], which gives the [Role] its parts name.
///
/// @param name the role's name within the component, such as `frame`, which the registry joins to
///   the last segment of the component's id
/// @param spatialClass the spatial class the role declares
/// @param scope whether the role is scoped
public record RoleDeclaration(Name name, SpatialClass spatialClass, Scope scope) {
  /// Checks the name, the class and the scope.
  ///
  /// @throws NullPointerException when the name, the class or the scope is null
  public RoleDeclaration {
    Objects.requireNonNull(name, "a role needs a name");
    Objects.requireNonNull(spatialClass, "a role needs a spatial class");
    Objects.requireNonNull(scope, "a role needs a scope");
  }
}
