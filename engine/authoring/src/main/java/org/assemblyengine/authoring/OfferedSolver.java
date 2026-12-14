package org.assemblyengine.authoring;

import java.util.Objects;
import org.assemblyengine.authoring.api.SolverDeclaration;

/// A solver a loaded part registered, known by its component's id and its name.
///
/// @param component the id of the component whose part registered it
/// @param declaration the solver as the part declared it
public record OfferedSolver(String component, SolverDeclaration declaration) {
  /// Checks the parts.
  public OfferedSolver {
    Objects.requireNonNull(component, "a solver needs its component");
    Objects.requireNonNull(declaration, "a solver needs its declaration");
  }
}
