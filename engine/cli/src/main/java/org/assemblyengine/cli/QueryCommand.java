package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae query`: prints the cells of a box from a stored snapshot or manifest, as runs along x. It
/// reads only the files of that snapshot, through the view the planner reads cells through, so a
/// tiled snapshot works unchanged. It reaches no server, reads no `servers.json`, loads no
/// extension, takes no lock and writes nothing.
@Command(
    name = "query",
    // The line the command list of `ae` shows. The help of this command starts with its usage line,
    // so the header is not written there ([Ae] leaves it out).
    header = "Prints the cells of a box from a stored snapshot.",
    description = {
      "Prints the cells of a box from a stored snapshot, as runs along x.",
      "It reads only the snapshot, and reaches no server."
    },
    customSynopsis = "ae query --snapshot <hash> --min <x,y,z> --max <x,y,z> [--help]",
    preprocessor = ArgumentOrder.ValuesAsRead.class)
final class QueryCommand implements SiteCommand {
  @Option(
      names = "--snapshot",
      order = 0,
      required = true,
      paramLabel = "<hash>",
      converter = Form.WrittenDigest.class,
      description = "The stored snapshot or manifest, by a prefix of its hash.")
  Form.Written snapshot;

  @Option(
      names = "--min",
      order = 1,
      required = true,
      paramLabel = "<x,y,z>",
      converter = Form.CellCorner.class,
      description = "The lowest corner of the box, in cells.")
  BoxQuery.Corner min;

  @Option(
      names = "--max",
      order = 2,
      required = true,
      paramLabel = "<x,y,z>",
      converter = Form.CellCorner.class,
      description = "The highest corner of the box, in cells.")
  BoxQuery.Corner max;

  /// A lowest corner past the highest on some axis shows only once both corners are read.
  @Override
  public Optional<Refusal> usage(UsageText.Typed line) {
    boolean inverted = min.x() > max.x() || min.y() > max.y() || min.z() > max.z();
    return inverted
        ? Optional.of(Refusal.of(UsageCause.INVALID_VALUE, UsageText.corners()))
        : Optional.empty();
  }

  /// Runs the command and returns how it ended, after emitting the event that says so. The size of
  /// the box is judged before any file is read.
  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.run(
        site,
        events,
        layout -> {
          events.emit(new Event.QueryStarted(snapshot, min, max));
          return SiteCommand.finish(
              events,
              new Engine(layout).query(new BoxQuery(snapshot.prefix(), min, max)),
              answer -> new Event.QueryAnswered(answer));
        });
  }
}
