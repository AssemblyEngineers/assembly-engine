package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;

/// A solver as a part declares it.
///
/// @param name the solver's name, unique among the solvers of its component
/// @param kinds the element kinds it solves, each once
/// @param solver what runs a solve
public record SolverDeclaration(Name name, List<Name> kinds, Solver solver) {
  /// Copies the kinds and checks the parts.
  ///
  /// @throws NullPointerException when a part is null or the list holds null
  /// @throws IllegalArgumentException when there is no kind or one twice
  public SolverDeclaration {
    Objects.requireNonNull(name, "a solver needs a name");
    kinds = List.copyOf(Objects.requireNonNull(kinds, "a solver needs its kinds"));
    Checks.kinds(kinds, "the solver " + name.text());
    Objects.requireNonNull(solver, "a solver declaration needs its solver");
  }
}
