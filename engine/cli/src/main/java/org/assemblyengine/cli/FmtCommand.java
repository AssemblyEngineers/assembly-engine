package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.FormatMode;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/// `ae fmt`: writes the design files and kits of the site, or those named, in canonical form, or
/// with `--check` refuses when one is not. It formats nothing when any of them has no canonical
/// form, and it loads no extension and needs no lock. `fmt --check` refuses on a negative answer.
@Command(
    name = "fmt",
    // The line the command list of `ae` shows. [Ae] leaves it out of this command's own help.
    header = "Writes the world's headers, design files and kits in canonical form.",
    description =
        "Writes the world's headers, design files and kits in canonical form. It does not check"
            + " kinds and members. ae validate does.",
    preprocessor = ArgumentOrder.FmtArguments.class)
final class FmtCommand implements SiteCommand {
  @Parameters(
      arity = "0..*",
      paramLabel = "<file>",
      description = "A design file or kit to format alone, by its path relative to the world root.")
  List<String> files = new ArrayList<>();

  @Option(
      names = "--check",
      description = "Refuse when a file is not in canonical form, and write nothing.")
  boolean check;

  /// A file that a run with no file argument would not format is a value the command does not take.
  @Override
  public Optional<Refusal> siteUsage(Path site) {
    if (files.isEmpty()) {
      return Optional.empty();
    }
    try {
      var engine = new Engine(WorldLayout.discover(site));
      if (engine.formats(files)) {
        return Optional.empty();
      }
      for (String file : files) {
        if (!engine.formats(List.of(file))) {
          return Optional.of(refused(file));
        }
      }
      return Optional.empty();
    } catch (IOException _) {
      // The run lists the site again, reports the failure, and reads nothing the listing lacks.
      return Optional.empty();
    }
  }

  /// The refusal of a file argument that names nothing the command formats.
  private static Refusal refused(String file) {
    return Refusal.of(
        UsageCause.INVALID_VALUE,
        UsageText.of(
            UsageText.refusedValue(file, "<file>"),
            "`ae fmt` takes the paths of this world's `.ae` and `.aekit` files, relative to the"
                + " world root with no `./`, such as `house/assembly.ae`."));
  }

  /// Runs the command and returns how it ended, after emitting the event that says so. Progress
  /// goes out as each file is read, and nothing is written until every file has formatted, so a
  /// refusal leaves the whole site as it was.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.explainFindings();
    FormatMode mode = check ? FormatMode.CHECK : FormatMode.REWRITE;
    events.emit(new Event.Started(mode));
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events,
                new Engine(layout)
                    .format(
                        mode,
                        files,
                        (done, total) -> events.emit(new Event.Progress(done, total)),
                        events::capture),
                formatted -> new Event.Finished(formatted.files(), formatted.rewritten())));
  }
}
