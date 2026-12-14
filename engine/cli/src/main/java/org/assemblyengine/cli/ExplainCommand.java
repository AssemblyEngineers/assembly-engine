package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;

/// `ae explain`: prints the catalog entry of one finding code. It reads the catalog the tool
/// carries and nothing else, so it needs no site, writes nothing, loads no extension and contacts
/// no server. A code of the right form that the catalog does not list refuses the command.
@Command(
    name = "explain",
    description = "Prints what a finding code means and how to fix it.",
    // The code comes first; picocli would write it after `--help`.
    customSynopsis = "ae explain <code> [--help]",
    preprocessor = ArgumentOrder.Arguments.class)
final class ExplainCommand implements SiteCommand {
  @Parameters(
      index = "0",
      paramLabel = "<code>",
      converter = Form.FindingCode.class,
      description = "The finding code: AE, a stage digit from 1 to 8 and three digits.")
  String code;

  /// Runs the command for the code and returns how it ended, after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.ExplainStarted(code));
    return SiteCommand.reportingFailure(
        events,
        () -> {
          Optional<Catalog.Entry> entry = Catalog.find(code);
          if (entry.isEmpty()) {
            var unknown = new Finding.Named(Code.UNKNOWN_CODE, Cause.UNKNOWN, Place.NONE, code);
            events.emit(new Event.Refused(List.of(unknown)));
            return ExitCode.REFUSED;
          }

          events.emit(new Event.Explained(entry.get()));
          return ExitCode.FINISHED;
        });
  }
}
