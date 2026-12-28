package org.assemblyengine.extension.api;

import java.util.Objects;

/// A role a part's content is owned under: its name, its spatial class and its scope. A component
/// gets each of its roles from [Registry#role], which names it after the component.
///
/// @param name the role's name, such as `shapes:frame`
/// @param spatialClass the spatial class the role declares
/// @param scope whether the role is scoped
/// @param runningWater whether owned air admits running water
public record Role(RoleName name, SpatialClass spatialClass, Scope scope, boolean runningWater) {
  /// A role whose air must stay clear of water.
  ///
  /// @param name the role's name
  /// @param spatialClass its spatial class
  /// @param scope whether it is scoped
  public Role(RoleName name, SpatialClass spatialClass, Scope scope) {
    this(name, spatialClass, scope, false);
  }

  /// Checks the name, the class and the scope.
  ///
  /// @throws NullPointerException when the name, the class or the scope is null
  public Role {
    Objects.requireNonNull(name, "a role needs a name");
    Objects.requireNonNull(spatialClass, "a role needs a spatial class");
    Objects.requireNonNull(scope, "a role needs a scope");
  }
}
