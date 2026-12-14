package org.assemblyengine.authoring.api;

/// What an authoring part declares its tools and solvers to while it registers. A tool is known by
/// its component's id and its name, and so is a solver.
public interface AuthoringRegistry {
  /// Declares a tool.
  ///
  /// @throws IllegalArgumentException when an earlier tool of the same part has the tool's name
  /// @throws IllegalStateException when the part's `register` has returned
  void tool(ToolDeclaration tool);

  /// Declares a solver.
  ///
  /// @throws IllegalArgumentException when an earlier solver of the same part has the solver's name
  /// @throws IllegalStateException when the part's `register` has returned
  void solver(SolverDeclaration solver);
}
