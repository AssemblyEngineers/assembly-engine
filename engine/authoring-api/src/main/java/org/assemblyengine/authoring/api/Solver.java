package org.assemblyengine.authoring.api;

/// Computes solved data for a single element from the inputs captured by the engine. The engine can
/// reuse a registered solver across jobs. Keep inputs, progress reporting and work specific to a
/// solve within its callback.
public interface Solver {
  /// Runs one solve. Poll [Job#cancelled()] between units of work and return promptly when it
  /// becomes true. The engine discards the outcome of a cancelled job and treats a thrown exception
  /// or null outcome as a job failure when the job has not been cancelled.
  ///
  /// @param problem the captured inputs and read-only queries for this invocation
  /// @param job the progress and cancellation channel for this invocation
  /// @return a [Solution] to propose a payload, or a [Stopped] to report why no solution is
  ///   available
  Outcome solve(Problem problem, Job job);
}
