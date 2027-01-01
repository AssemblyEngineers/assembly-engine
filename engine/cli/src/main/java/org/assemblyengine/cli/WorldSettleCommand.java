package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// Finish recorded work without starting another transaction.
@Command(
    name = "settle",
    description = "Reconcile unfinished world operations.",
    preprocessor = ArgumentOrder.Arguments.class)
final class WorldSettleCommand implements SiteCommand {
  @Option(
      names = "--servers",
      paramLabel = "<file>",
      description = "The server configuration relative to the world, default servers.json.")
  private String servers = "servers.json";

  @Override
  public ExitCode run(Path root, EventSink events) {
    return WorldCommand.runSettlement(
        root,
        events,
        layout -> {
          events.emit(new Event.SettleStarted());
          return SiteCommand.finish(
              events, Engine.settle(layout, servers), _ -> new Event.Settled());
        });
  }
}
