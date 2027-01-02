package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;

/// A command that runs on the site in the current directory: the last command word of a line that
/// parses, with its arguments bound by picocli.
sealed interface SiteCommand
    permits WorldCreateCommand,
        WorldInspectCommand,
        WorldSettleCommand,
        WorldConversionCommand.Convert,
        WorldConversionCommand.Undo,
        WorldConversionCommand.Recover,
        LspCommand,
        ServeCommand,
        BatchCommand,
        GuideCommand,
        FmtCommand,
        KitHeightsCommand,
        FixCommand,
        ValidateCommand,
        FetchRegistryCommand,
        FetchSnapshotCommand,
        InfoCommand,
        PruneSnapshotsCommand,
        PruneSceneCommand,
        PlanCommand,
        ApplyCommand,
        RollbackCommand,
        CheckCommand,
        RenderCommand,
        QueryCommand,
        AssetsBuildCommand,
        ReceiptNoteCommand,
        IndexVerifyCommand,
        IndexDiffCommand,
        IndexAcceptDriftCommand,
        ComponentAddCommand,
        ComponentRemoveCommand,
        ExplainCommand,
        SolveCommand,
        UpdateCommand,
        CheckSolveCommand {
  /// Runs the command on the site and returns how it ended, after emitting the event that says so.
  ExitCode run(Path site, EventSink events);

  /// The refusal that only the whole command line shows, once it has parsed and before any event,
  /// or empty when there is none. What was typed is there to say what to type instead.
  default Optional<Refusal> usage(UsageText.Typed line) {
    return Optional.empty();
  }

  /// The refusal that only the files of the site show, once the line has parsed and before any
  /// event, or empty when there is none.
  default Optional<Refusal> siteUsage(Path site) {
    return Optional.empty();
  }

  /// The part of a command that calls the engine, after the command's started event.
  @FunctionalInterface
  interface Attempt {
    /// Calls the engine, emits the event of how it ended and returns the exit status.
    ExitCode run() throws EngineIoException;
  }

  /// Emits the event that says how an outcome ended and returns the exit status of that ending: the
  /// event `finished` makes from what a done operation gave, or the refused event with the
  /// findings.
  ///
  /// @param finished makes the event of a done operation from what it gave
  static <T> ExitCode finish(EventSink events, Outcome<T> outcome, Function<T, Event> finished) {
    return switch (outcome) {
      case Outcome.Done<T>(var value) -> {
        events.emit(finished.apply(value));
        yield ExitCode.FINISHED;
      }
      case Outcome.Refused<T>(var findings) -> {
        events.emit(new Event.Refused(findings));
        yield ExitCode.REFUSED;
      }
    };
  }

  /// Runs the attempt. An [EngineIoException], an [IllegalStateException] (which includes a broken
  /// invariant of the engine), an [IllegalArgumentException] or a [NullPointerException] ends the
  /// command with a failed event and the exit status of that fault, so a script reads the failure
  /// from the status. Any other exception is not caught here.
  static ExitCode reportingFailure(EventSink events, Attempt attempt) {
    return reportingFailure(events, () -> {}, attempt);
  }

  /// Runs the attempt as [#reportingFailure(EventSink, Attempt)] does, and runs `beforeFailed`
  /// before the failed event is emitted, for a command that holds its output back until it has
  /// something to print.
  static ExitCode reportingFailure(EventSink events, Runnable beforeFailed, Attempt attempt) {
    try {
      return attempt.run();
    } catch (EngineIoException
        | IllegalStateException
        | IllegalArgumentException
        | NullPointerException e) {
      CommandLog.failed(e);
      beforeFailed.run();
      Event.Fault fault = Faults.of(e);
      events.emit(new Event.Failed(fault));
      return fault.exitCode();
    }
  }
}
