package org.assemblyengine.authoring.api;

/// Proposes data files and new elements from boxes in the world. The engine can reuse a registered
/// surveyor across jobs. Keep inputs, progress reporting and work specific to a survey within its
/// callback.
///
/// The same problem has to give the same outcome, byte for byte. A survey has no clock, no random
/// state and no files of its own to read.
///
/// @since 0.2.5
public interface Surveyor {
  /// Runs one survey. Poll [Job#cancelled()] between units of work and return promptly when it
  /// becomes true. The engine discards the outcome of a cancelled job and treats a thrown exception
  /// or null outcome as a job failure when the job has not been cancelled.
  ///
  /// @param problem the request and read-only queries for this invocation
  /// @param job the progress and cancellation channel for this invocation
  /// @return a [SurveyProposal], or a [Stopped] to report why there is nothing to propose
  SurveyOutcome survey(SurveyProblem problem, Job job);
}
