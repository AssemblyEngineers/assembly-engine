package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.WorldSettlement;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.world.WorldSubmission;
import picocli.CommandLine.Command;

/// Commands for inspecting and managing a world.
@Command(
    name = "world",
    description = "Create or inspect a world, convert a site or settle pending work.",
    subcommands = {
      WorldCreateCommand.class,
      WorldInspectCommand.class,
      WorldSettleCommand.class,
      WorldConversionCommand.Convert.class,
      WorldConversionCommand.Undo.class,
      WorldConversionCommand.Recover.class
    },
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class WorldCommand {
  /// A command on the selected world, retaining the root for every relative argument.
  @FunctionalInterface
  interface Operation<T> {
    /// Execute against the selected target and report the command's outcome.
    ExitCode run(T target) throws EngineIoException;
  }

  /// Select the validated target before emitting a command's started event.
  @FunctionalInterface
  private interface Selection<T> {
    /// Resolve the command target or report the directory that prevented selection.
    T select(Path directory) throws IOException;
  }

  /// Reject an invalid or original root before starting work or acquiring the world lock.
  static ExitCode run(Path directory, EventSink events, Operation<WorldLayout> operation) {
    return run(
        directory,
        events,
        WorldLayout::discover,
        layout -> {
          events.inWorld(layout.root());
          return operation.run(layout);
        });
  }

  /// Plans and receipts select their own assembly, independently of the working directory.
  @FunctionalInterface
  interface Submission {
    /// Run against the selected world, preserving refusals from its checked evidence.
    ExitCode run(WorldSubmission target) throws EngineIoException, WorldView.Invalid;
  }

  /// A shared submission can refuse evidence after its started event.
  static ExitCode runSubmission(Path directory, EventSink events, Submission operation) {
    return run(
        directory,
        events,
        WorldSubmission::discover,
        submission -> {
          events.inWorld(submission.root());
          try {
            return operation.run(submission);
          } catch (WorldView.Invalid invalid) {
            CommandLog.refused("the shared submission was refused");
            events.worldFailure(invalid.path(), invalid.getMessage());
            return ExitCode.REFUSED;
          }
        });
  }

  /// Settlement alone can finish a shared publication.
  static ExitCode runSettlement(Path directory, EventSink events, Operation<WorldView> operation) {
    return run(
        directory,
        events,
        WorldLayout::discoverForSettlement,
        layout -> {
          events.inWorld(layout.root());
          return operation.run(layout);
        });
  }

  /// Settlement can address a closed root before attempting ordinary discovery.
  static ExitCode runWorldSettlement(
      Path directory, EventSink events, Operation<WorldSettlement> operation) {
    return run(
        directory,
        events,
        WorldSettlement::select,
        layout -> {
          events.inWorld(layout.root());
          return operation.run(layout);
        });
  }

  /// Only info can run against a directory ready for creation.
  static ExitCode runInfo(Path directory, EventSink events, Operation<Path> operation) {
    return run(
        directory,
        events,
        WorldLayout::infoRoot,
        root -> {
          events.inWorld(root);
          return operation.run(root);
        });
  }

  /// Use the same refusal and I/O diagnostics for both kinds of selection.
  private static <T> ExitCode run(
      Path directory, EventSink events, Selection<T> selection, Operation<T> operation) {
    T target;
    try {
      target = selection.select(directory);
    } catch (WorldView.Invalid invalid) {
      if (Files.notExists(directory)) {
        CommandLog.refused(invalid);
        events.emit(
            new Event.Failed(
                new Event.Fault.Io(".", "opening the world failed: NoSuchFileException")));
        return ExitCode.IO;
      }
      events.worldFailure(invalid);
      return ExitCode.REFUSED;
    } catch (IOException failure) {
      CommandLog.failed(failure);
      events.worldFailure(".", "Could not open the world.");
      return ExitCode.IO;
    }
    return SiteCommand.reportingFailure(events, () -> operation.run(target));
  }
}
