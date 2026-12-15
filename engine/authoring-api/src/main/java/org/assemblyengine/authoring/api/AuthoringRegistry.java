package org.assemblyengine.authoring.api;

/// Registers a component's tools and solvers within [Authoring#register(AuthoringRegistry)]. Both
/// are identified by component ID and declaration name, with separate name spaces for tools and
/// solvers.
public interface AuthoringRegistry {
  /// Makes a tool available for its declared kinds.
  ///
  /// @param tool the capabilities and session factory to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the name is already registered or an engine-supplied
  ///   handle tool names an unknown kind or a member other than a box or positions member
  /// @throws IllegalStateException when registration has closed
  void tool(ToolDeclaration tool);

  /// Makes a solver available for its declared kinds.
  ///
  /// @param solver the supported kinds and callback to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the solver name is already registered
  /// @throws IllegalStateException when registration has closed
  void solver(SolverDeclaration solver);
}
