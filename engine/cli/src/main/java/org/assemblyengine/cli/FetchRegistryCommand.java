package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae fetch registry`: fetches the registry dump of a server of `servers.json` and stores it in
/// the site.
@Command(
    name = "registry",
    description = {"Fetches the registry dump of a server.", ServerSetup.HELP},
    preprocessor = ArgumentOrder.Arguments.class)
final class FetchRegistryCommand implements SiteCommand {
  @Option(
      names = "--servers",
      required = true,
      paramLabel = "<file>",
      description = "The path to servers.json relative to the world root.")
  String servers;

  @Option(
      names = "--server",
      required = true,
      paramLabel = "<name>",
      description = "The server of servers.json to fetch from.")
  String server;

  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.runSettlement(
        site,
        events,
        layout ->
            FetchCommand.run(
                events,
                "registry",
                server,
                () -> Engine.fetchRegistry(layout, servers, server).map(Event.Stored::new)));
  }
}
