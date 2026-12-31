package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae info`: asks a server of `servers.json` for its info and prints its game, mod, protocol and
/// dimensions. It is a shown command that holds the server's key for its one request, `GET
/// /v1/info`, which it reads as a fetch reads it. It stores nothing and takes no lock.
@Command(
    name = "info",
    // The line the command list of `ae` shows. The help of this command starts with its usage line,
    // so the header is not written there ([Ae] leaves it out).
    header = "Lists the dimensions of a server.",
    description = {
      "Lists the dimensions of a server, with the game, mod and protocol it reports.",
      "It sends one request, and writes nothing.",
      "Before creation, run it in the final world folder. The server must list it."
    },
    customSynopsis = "ae info --servers <file> --server <name> [--help]",
    footer = {
      "",
      "Example with snapshot and registry hashes set after fetching them",
      "ae info --servers servers.json --server main",
      "ae world create hall --assembly bay --dimension minecraft:overworld \\",
      "  --min 0,-1,0 --max 15,15,15",
      "ae plan --assembly bay --snapshot \"$snapshot\" --registry \"$registry\""
    },
    preprocessor = ArgumentOrder.Arguments.class)
final class InfoCommand implements SiteCommand {
  @Option(
      names = "--servers",
      order = 0,
      required = true,
      paramLabel = "<file>",
      description = "Absolute path or path relative to the world folder.")
  String servers;

  @Option(
      names = "--server",
      order = 1,
      required = true,
      paramLabel = "<name>",
      description = "The server of servers.json to ask.")
  String server;

  /// Runs the command and returns how it ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.runInfo(
        site,
        events,
        root -> {
          events.emit(new Event.InfoStarted(server));
          return SiteCommand.finish(
              events, new Engine(root).info(servers, server), info -> new Event.Informed(info));
        });
  }
}
