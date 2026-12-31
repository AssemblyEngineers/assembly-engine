package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.ScenePruneRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae prune scene`: removes every file of the site's scene store but the tiles and design cells
/// files `--keep` names. It reaches no server, writes no world, reads no clock and takes no lock,
/// so whoever runs it runs it with no scene request in flight.
@Command(
    name = "scene",
    description = "Removes the scene tiles and design cells files that nothing keeps.",
    preprocessor = ArgumentOrder.OneFormArguments.class)
final class PruneSceneCommand implements SiteCommand {
  @Option(
      names = "--keep",
      // One value after each `--keep`, so the next option is never read as a digest.
      arity = "1",
      paramLabel = "<digest>",
      converter = Form.SceneDigest.class,
      description = "The digest of a tile or design cells file to keep. Given once for each.")
  List<String> keep = List.of();

  @Option(names = "--dry-run", description = "List what would be removed and remove nothing.")
  boolean dryRun;

  /// Prunes the store, or with `--dry-run` lists what it would prune, and returns how it ended,
  /// after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    events.emit(new Event.ScenePruneStarted());
    var request = new ScenePruneRequest(keep, dryRun);
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events, new Engine(layout).pruneScene(request), Event.SceneFilesPruned::new));
  }
}
