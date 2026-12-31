package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.PruneRequest;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae prune snapshots`: removes the manifests and the stored snapshots that no plan, `--keep` and
/// no interrupted fetch needs. It reaches no server, writes no world and reads no clock, so what it
/// removes depends on the site's files alone. It refuses at once, removing nothing, while a fetch,
/// a plan or another prune runs on the site.
@Command(
    name = "snapshots",
    description = "Removes the manifests and stored snapshots that nothing keeps.",
    preprocessor = ArgumentOrder.Arguments.class)
final class PruneSnapshotsCommand implements SiteCommand {
  @Option(
      names = "--keep",
      // One value after each `--keep`, so the next option is never read as a hash.
      arity = "1",
      paramLabel = "<hash>",
      converter = Form.Digest.class,
      description = "A hash of a snapshot or manifest to keep. Given once for each.")
  List<DigestPrefix> keep = List.of();

  @Option(
      names = "--abandon-fetches",
      description = "Remove the journals of interrupted fetches and the tiles only they list.")
  boolean abandonFetches;

  @Option(names = "--dry-run", description = "List what would be removed and remove nothing.")
  boolean dryRun;

  /// Prunes the store, or with `--dry-run` lists what it would prune, and returns how it ended,
  /// after emitting the event that says so.
  @Override
  public ExitCode run(Path site, EventSink events) {
    var request = new PruneRequest(keep, abandonFetches, dryRun);
    events.emit(new Event.PruneStarted(request));
    return WorldCommand.run(
        site,
        events,
        layout ->
            SiteCommand.finish(
                events, new Engine(layout).pruneSnapshots(request), Event.SnapshotsPruned::new));
  }
}
