package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import picocli.CommandLine.Command;

/// Commands for inspecting and managing a world.
@Command(
    name = "world",
    description = "Create or inspect a world, convert a site or settle unfinished work.",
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
  interface Operation {
    /// Execute against the selected layout and report the command's outcome.
    ExitCode run(WorldLayout layout) throws EngineIoException;
  }

  /// Reject an invalid or original root before starting work or acquiring the world lock.
  static ExitCode run(Path directory, EventSink events, Operation operation) {
    WorldLayout layout;
    try {
      layout = WorldLayout.discover(directory);
    } catch (WorldView.Invalid invalid) {
      if (Files.notExists(directory)) {
        events.emit(
            new Event.Failed(
                new Event.Fault.Io(".", "opening the world failed: NoSuchFileException")));
        return ExitCode.IO;
      }
      events.worldFailure(invalid);
      return ExitCode.REFUSED;
    } catch (IOException failure) {
      events.worldFailure(".", "Could not open the world.");
      return ExitCode.IO;
    }
    return SiteCommand.reportingFailure(events, () -> operation.run(layout));
  }
}
