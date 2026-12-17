package org.assemblyengine.cli;

import java.nio.file.Path;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.FormatMode;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae fmt`: writes every file the language reads in canonical form, or with `--check` refuses when
/// a file is not. It formats nothing when any file has a syntax finding, and it loads no extension
/// and needs no lock. `fmt --check` refuses on a negative answer.
@Command(
    name = "fmt",
    description = "Writes every file of the site in canonical form.",
    preprocessor = ArgumentOrder.Arguments.class)
final class FmtCommand implements SiteCommand {
  @Option(
      names = "--check",
      description = "Refuse when a file is not in canonical form, and write nothing.")
  boolean check;

  /// Runs the command and returns how it ended, after emitting the event that says so. Progress
  /// goes out as each file is read, and nothing is written until every file has formatted, so a
  /// refusal leaves the whole site as it was.
  @Override
  public ExitCode run(Path site, EventSink events) {
    FormatMode mode = check ? FormatMode.CHECK : FormatMode.REWRITE;
    events.emit(new Event.Started(mode));
    return SiteCommand.reportingFailure(
        events,
        () ->
            SiteCommand.finish(
                events,
                new Engine(site)
                    .format(mode, (done, total) -> events.emit(new Event.Progress(done, total))),
                formatted -> new Event.Finished(formatted.files(), formatted.rewritten())));
  }
}
