package org.assemblyengine.authoring.api;

/// Works out geometry for an element, and returns a solved payload or stops and says where.
public interface Solver {
  /// Runs one solve. A solve that throws fails its job, so a solver that wants to say why it gave
  /// up returns a [Stopped].
  ///
  /// @param problem what the solve reads
  /// @param job the solve's channel back: its progress and whether it was cancelled
  Outcome solve(Problem problem, Job job);
}
