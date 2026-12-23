package org.assemblyengine.authoring.api;

import java.util.Objects;

/// Registers a component's tools, solvers and surveys within
/// [Authoring#register(AuthoringRegistry)]. Each is identified by component ID and declaration
/// name, with separate name spaces for tools, solvers and surveys.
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

  /// Makes a survey available, which starts from boxes in the world and not from an element.
  ///
  /// @param survey the settings and callback to register
  /// @throws NullPointerException when the declaration is null
  /// @throws IllegalArgumentException when the survey name is already registered or the
  ///   presentation of a setting is refused
  /// @throws IllegalStateException when registration has closed
  /// @throws UnsupportedOperationException if this implementation does not support surveys
  /// @since 0.2.5
  default void survey(SurveyDeclaration survey) {
    Objects.requireNonNull(survey, "a survey needs a declaration");
    throw new UnsupportedOperationException("Surveys are not supported");
  }
}
