package org.assemblyengine.authoring;

import java.util.Objects;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Solution;

/// What the worker gives `ae serve` when a solve returns or throws.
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

  /// The solve found no answer it could give: the job ends `stopped`, with no data.
  ///
  /// @param outcome its summary and stops in their order
  record Stopped(org.assemblyengine.authoring.api.Stopped outcome) implements JobEnd {
    /// Checks the outcome.
    public Stopped {
      Objects.requireNonNull(outcome, "a stopped job needs its outcome");
    }
  }

  /// The solve threw, returned no outcome or named a member that is not declared solved: the job
  /// ends `failed`, with no stops.
  ///
  /// @param summary the throwable's binary class name, followed by `: ` and its message when it has
  ///   one, or `solve returned no outcome`
  record Failed(String summary) implements JobEnd {
    /// Checks the summary.
    public Failed {
      Objects.requireNonNull(summary, "a failed job needs its summary");
    }
  }

  /// The job was cancelled before the solve returned or threw, so nothing of what it gave reaches
  /// `ae serve`, only that it ended.
  record Ended() implements JobEnd {}

  /// The end a solve's outcome gives, before the worker checks the member a solution names.
  static JobEnd of(Outcome outcome) {
    return switch (outcome) {
      case Solution solution -> new Done(solution);
      case org.assemblyengine.authoring.api.Stopped stopped -> new Stopped(stopped);
    };
  }
}
