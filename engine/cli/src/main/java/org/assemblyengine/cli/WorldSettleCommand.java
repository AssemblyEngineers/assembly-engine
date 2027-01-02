package org.assemblyengine.cli;

import java.nio.file.Path;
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
    return WorldCommand.runWorldSettlement(
        root,
        events,
        settlement -> {
          events.emit(new Event.SettleStarted());
          return SiteCommand.finish(events, settlement.settle(servers), Event.Settled::new);
        });
  }
}
