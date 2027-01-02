package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.world.IndexDrift;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae index diff`: answers whether the site's ownership index has drift against a stored snapshot.
/// It takes no lock and writes no file, reads no extension code and contacts no server. Every
/// verdict is an answer, so the command finishes with each, and only a fault ends it otherwise.
@Command(
    name = "diff",
    description = "Answers whether the world's ownership index has drift against a snapshot.",
    preprocessor = ArgumentOrder.Arguments.class)
final class IndexDiffCommand implements SiteCommand {
  @Option(
      names = "--snapshot",
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot: its digest or a prefix of it.")
  DigestPrefix snapshot;

  /// Runs the diff against the stored snapshot the prefix names and returns how it ended, after
  /// emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.DiffStarted(snapshot));
    return WorldCommand.runSettlement(
        site,
        events,
        layout -> {
          events.emit(new Event.Diffed(IndexDrift.diff(layout, snapshot)));
          return ExitCode.FINISHED;
        });
  }
}
