package org.assemblyengine.authoring;

import java.util.Objects;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SurveyOutcome;
import org.assemblyengine.authoring.api.SurveyProposal;

/// What the worker gives `ae serve` when a solve or a survey returns or throws.
public sealed interface JobEnd {
  /// The solve returned a payload and optional store files: the job ends `done`.
  ///
  /// @param solution the solved member, payload, store files and ordered report
  record Done(Solution solution) implements JobEnd {
    /// Checks the solution.
    public Done {
      Objects.requireNonNull(solution, "a done job needs its solution");
    }
  }

  /// The survey returned a proposal: the job ends `done` once the proposal is checked.
  ///
  /// @param proposal the data files, new elements and report
  record Proposed(SurveyProposal proposal) implements JobEnd {
    /// Checks the proposal.
    public Proposed {
      Objects.requireNonNull(proposal, "a proposing job needs its proposal");
    }
  }

  /// The callback found no answer it could give: the job ends `stopped`, with no data.
  ///
  /// @param outcome its summary and stops in their order
  record Stopped(org.assemblyengine.authoring.api.Stopped outcome) implements JobEnd {
    /// Checks the outcome.
    public Stopped {
      Objects.requireNonNull(outcome, "a stopped job needs its outcome");
    }
  }

  /// The callback threw or returned no outcome, or what it returned is refused: the job ends
  /// `failed`, with no stops.
  ///
  /// @param summary why, which for a throwable is its binary class name, followed by `: ` and its
  ///   message when it has one
  record Failed(String summary) implements JobEnd {
    /// Checks the summary.
    public Failed {
      Objects.requireNonNull(summary, "a failed job needs its summary");
    }
  }

  /// The job was cancelled before the callback returned or threw, so nothing of what it gave
  /// reaches `ae serve`, only that it ended.
  record Ended() implements JobEnd {}

  /// The end a solve's outcome gives, before the worker checks the member a solution names.
  static JobEnd of(Outcome outcome) {
    return switch (outcome) {
      case Solution solution -> new Done(solution);
      case org.assemblyengine.authoring.api.Stopped stopped -> new Stopped(stopped);
    };
  }

  /// The end a survey's outcome gives, before the worker checks its proposal.
  static JobEnd ofSurvey(SurveyOutcome outcome) {
    return switch (outcome) {
      case SurveyProposal proposal -> new Proposed(proposal);
      case org.assemblyengine.authoring.api.Stopped stopped -> new Stopped(stopped);
    };
  }
}
