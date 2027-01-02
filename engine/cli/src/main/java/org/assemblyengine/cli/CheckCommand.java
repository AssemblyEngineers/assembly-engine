package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.CheckBuild;
import org.assemblyengine.engine.command.DigestPrefix;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae check`: answers whether the build a done apply receipt of the site applied landed, against a
/// snapshot fetched after the apply. It reads the receipt store, the applied plan, the ownership
/// index, the stored snapshot and the design files, plans nothing, contacts no server, loads no
/// extension and writes no file. Every verdict is an answer, so the command finishes with each, and
/// only a fault ends it otherwise.
@Command(
    name = "check",
    description =
        "Answers whether the build an apply receipt applied landed, against a snapshot fetched"
            + " after the apply.",
    // The receipt id comes first; picocli would write it after the options.
    customSynopsis = "ae check <receipt> --snapshot <hash> [--help]",
    preprocessor = ArgumentOrder.Arguments.class)
final class CheckCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<receipt>",
      converter = Form.ReceiptId.class,
      description = "The apply receipt: r- and 12 digits, or the path ae apply prints.")
  String receipt;

  @Option(
      names = "--snapshot",
      required = true,
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "The stored snapshot read after the apply: its digest or a prefix of it.")
  DigestPrefix snapshot;

  /// Runs the check for the receipt against the stored snapshot the prefix names and returns how it
  /// ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.CheckStarted(receipt, snapshot));
    return WorldCommand.runSettlement(
        site,
        events,
        layout -> {
          events.emit(new Event.Checked(receipt, CheckBuild.run(layout, receipt, snapshot)));
          return ExitCode.FINISHED;
        });
  }
}
