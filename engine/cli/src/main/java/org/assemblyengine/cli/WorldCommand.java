package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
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

  /// Runs `inside` with the world that holds the directory, or `outside` where there is none.
  static ExitCode runInsideOrOutside(
      Path directory,
      EventSink events,
      Operation<WorldLayout> inside,
      SiteCommand.Attempt outside) {
    try {
      if (hasWorldHeader(directory)) return run(directory, events, inside);
    } catch (WorldView.Invalid interrupted) {
      events.worldFailure(interrupted);
      return ExitCode.REFUSED;
    }
    return SiteCommand.reportingFailure(events, outside);
  }

  /// During conversion or undo the header can be absent even while the enclosing root is fenced.
  private static boolean hasWorldHeader(Path directory) throws WorldView.Invalid {
    for (Path parent = directory.toAbsolutePath(); parent != null; parent = parent.getParent()) {
      WorldLayout.checkFence(parent);
      if (Files.exists(parent.resolve("world.ae"), LinkOption.NOFOLLOW_LINKS)) return true;
    }
    return false;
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
