package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae index accept-drift`: retires the records of the site's ownership index that drifted against
/// a stored snapshot, under the index lock, and keeps their evidence in an acceptance file. It has
/// no undo, reads no extension code and contacts no server.
@Command(
    name = "accept-drift",
    description =
        "Retires the records of the world's ownership index that drifted against a snapshot. It"
            + " has no undo.",
    preprocessor = ArgumentOrder.Arguments.class)
final class IndexAcceptDriftCommand implements SiteCommand {
  @Option(
      names = "--snapshot",
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  DigestPrefix snapshot;

  /// Runs the acceptance against the stored snapshot the prefix names and returns how it ended,
  /// after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.AcceptStarted(snapshot));
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events,
                new Engine(layout).acceptDrift(snapshot),
                accepted -> new Event.Accepted(accepted.accepted(), accepted.acceptance())));
  }
}
