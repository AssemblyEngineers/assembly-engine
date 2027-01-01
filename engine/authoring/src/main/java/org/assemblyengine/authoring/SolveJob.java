package org.assemblyengine.authoring;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.SurveyOutcome;
import org.assemblyengine.authoring.api.SurveyProblem;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;

/// One job of the worker: one call of a solver or a survey, its progress on the way and the cancel
/// it sees.
///
/// The call runs on the thread that calls `run`, and [#cancel] comes from the thread that takes `ae
/// serve`'s requests, so the worker reads its input while a job runs. A progress reaches `ae serve`
/// in the order of the calls, only while the call runs and only until the cancel is taken. Once it
/// is taken, nothing of what the callback gives reaches `ae serve` but that the job ended.
public final class SolveJob {
  private static final String NO_OUTCOME = "solve returned no outcome";
  private static final String NO_SURVEY_OUTCOME = "survey returned no outcome";

  private final Catalog catalog;
  private final ProgressSink sink;
  private final Job job = new Channel();
  // Guarded by this job's monitor, which every progress, cancel and end takes.
  private boolean started;
  private boolean running;
  private boolean cancelled;
  private @Nullable Throwable thrown;

  /// Where a job's progress goes.
  @FunctionalInterface
  public interface ProgressSink {
    /// Gives `ae serve` one progress of the job.
    ///
    /// @param done the work done, at least 0
    /// @param total the work in all, at least `done`, or empty for a solve that cannot tell
    void progress(long done, OptionalLong total);
  }

  /// A job of the worker's loaded parts that has not started.
  public SolveJob(Catalog catalog, ProgressSink sink) {
    this.catalog = catalog;
    this.sink = sink;
  }

  /// Takes `ae serve`'s cancel of the job: the callback sees it from now on, and gives nothing
  /// more.
  public synchronized void cancel() {
    cancelled = true;
  }

  /// Runs the solve and gives what the worker gives `ae serve` when it returns or throws.
  ///
  /// @param element the name of the solved element
  /// @param dataFiles the members of type `DATA_FILE` that the solved element's kind declares
  /// @throws IllegalStateException when the job has run before
  public JobEnd run(OfferedSolver solver, Problem problem, Name element, List<Name> dataFiles) {
    Calls.Called<Outcome> called =
        call(solver.component(), () -> solver.declaration().solver().solve(problem, job));
    if (isCancelled()) return new JobEnd.Ended();

    return switch (called) {
      case Calls.Called.Threw<Outcome>(Throwable failure) -> failed(failure);
      case Calls.Called.GaveNull<Outcome> _ -> new JobEnd.Failed(NO_OUTCOME);
      case Calls.Called.Gave<Outcome>(Outcome outcome) ->
          reportable(checked(outcome, element, dataFiles));
    };
  }

  /// Runs the survey and gives what the worker gives `ae serve` when it returns or throws.
  ///
  /// @throws IllegalStateException when the job has run before
  public JobEnd run(OfferedSurvey survey, SurveyProblem problem) {
    Calls.Called<SurveyOutcome> called =
        call(survey.component(), () -> survey.declaration().surveyor().survey(problem, job));
    if (isCancelled()) return new JobEnd.Ended();

    return switch (called) {
      case Calls.Called.Threw<SurveyOutcome>(Throwable failure) -> failed(failure);
      case Calls.Called.GaveNull<SurveyOutcome> _ -> new JobEnd.Failed(NO_SURVEY_OUTCOME);
      case Calls.Called.Gave<SurveyOutcome>(SurveyOutcome outcome) ->
          reportable(JobEnd.ofSurvey(outcome));
    };
  }

  /// What the callback threw, which the summary of the end names without its stack trace. Empty
  /// before the end, after a cancel and when the job failed for what the callback returned.
  public synchronized Optional<Throwable> thrown() {
    return Optional.ofNullable(thrown);
  }

  private synchronized JobEnd failed(Throwable failure) {
    thrown = failure;
    return new JobEnd.Failed(summary(failure));
  }

  /// Makes the job's one call into a part, during which its progress is taken.
  private <T> Calls.Called<T> call(String component, Callable<T> callback) {
    synchronized (this) {
      if (started) {
        throw new IllegalStateException("a job runs one callback");
      }
      started = true;
      running = true;
    }
    Calls.Called<T> called = catalog.calls().call(catalog.loader(component), callback);
    synchronized (this) {
      running = false;
    }
    return called;
  }

  /// The end of an outcome, failing a solution with a member that is no data file member of the
  /// kind as a solve that throws an [IllegalArgumentException] would. The first such member in the
  /// order the solution gives them is named.
  private static JobEnd checked(Outcome outcome, Name element, List<Name> dataFiles) {
    if (outcome instanceof Solution solution) {
      var unknown =
          Stream.concat(
                  Stream.of(solution.member()),
                  solution.others().stream().map(SolvedMember::member))
              .filter(member -> !dataFiles.contains(member))
              .findFirst();
      if (unknown.isPresent()) {
        return new JobEnd.Failed(
            IllegalArgumentException.class.getName()
                + ": "
                + unknown.orElseThrow().text()
                + " is not a data file member of "
                + element.text());
      }
    }
    return JobEnd.of(outcome);
  }

  /// The end as it is, or a failure when its summary or the text of a stop cannot be written: the
  /// job's report is JSON, and the message that carried such a text would end the worker.
  private static JobEnd reportable(JobEnd end) {
    boolean written =
        switch (end) {
          case JobEnd.Done(var solution) -> written(solution.summary(), solution.stops());
          case JobEnd.Proposed(var proposal) -> written(proposal.summary(), proposal.stops());
          case JobEnd.Stopped(var outcome) -> written(outcome.summary(), outcome.stops());
          case JobEnd.Failed _, JobEnd.Ended _ -> true;
        };
    return written
        ? end
        : new JobEnd.Failed(
            IllegalArgumentException.class.getName()
                + ": a text of the report is not valid Unicode");
  }

  private static boolean written(String summary, List<Stop> stops) {
    return unicode(summary) && stops.stream().allMatch(stop -> unicode(stop.reason()));
  }

  /// Whether a text has no half of a surrogate pair, which UTF-8 cannot write.
  private static boolean unicode(String text) {
    return StandardCharsets.UTF_8.newEncoder().canEncode(text);
  }

  /// The binary class name of a throwable, followed by `: ` and its message when it has one. A
  /// message that cannot be written is said to be so.
  static String summary(Throwable thrown) {
    String name = thrown.getClass().getName();
    String message = thrown.getMessage();
    if (message == null) return name;
    return name + ": " + (unicode(message) ? message : "its message is not valid Unicode");
  }

  /// Gives a progress while the callback runs and before the cancel is taken.
  private synchronized void report(long done, OptionalLong total) {
    if (running && !cancelled) {
      sink.progress(done, total);
    }
  }

  private synchronized boolean isCancelled() {
    return cancelled;
  }

  /// The job's channel a callback is given.
  private final class Channel implements Job {
    @Override
    public void progress(long done, long total) {
      if (done < 0 || total < done) {
        throw new IllegalArgumentException(
            "a progress of " + done + " of " + total + " is below 0 or past its total");
      }
      report(done, OptionalLong.of(total));
    }

    @Override
    public void progress(long done) {
      if (done < 0) {
        throw new IllegalArgumentException("a progress of " + done + " is below 0");
      }
      report(done, OptionalLong.empty());
    }

    @Override
    public boolean cancelled() {
      return isCancelled();
    }
  }
}
