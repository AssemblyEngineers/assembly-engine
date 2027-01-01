package org.assemblyengine.cli;

import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import picocli.CommandLine.Command;

/// `ae fetch`: fetches a snapshot of a box or a registry dump from a server of `servers.json` and
/// stores the answer in the site, named by its content hash. It is the one command that contacts a
/// server; `ae plan` reads only what it stored. The word after `fetch` says what to fetch.
@Command(
    name = "fetch",
    description = {
      "Fetches a file from a server and stores it in the world, named by its hash.",
      ServerSetup.HELP,
      ServerSetup.GUIDE
    },
    subcommands = {FetchRegistryCommand.class, FetchSnapshotCommand.class},
    synopsisSubcommandLabel = "COMMAND",
    preprocessor = ArgumentOrder.CommandWord.class)
final class FetchCommand {
  /// What a fetch asks the engine for: the stored file, or a refusal.
  @FunctionalInterface
  interface Request {
    /// Asks the engine to fetch and store the file.
    Outcome<Event.Stored> fetch() throws EngineIoException;
  }

  /// Runs a fetch of a kind of file (`registry` or `snapshot`) from a server and returns how it
  /// ended, after emitting the event that says so.
  static ExitCode run(EventSink events, String kind, String server, Request request) {
    events.emit(new Event.FetchStarted(kind, server));
    return SiteCommand.reportingFailure(
        events, () -> SiteCommand.finish(events, request.fetch(), stored -> stored));
  }
}
