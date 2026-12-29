package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.UsageCause;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae fetch snapshot`: fetches a snapshot of a box of chunks from a server of `servers.json` and
/// stores it in the site, or fetches the tiles of some regions in one stream, stores each as a
/// snapshot and writes the manifest that lists them. The coordinates and counts of the box are
/// whole numbers, which picocli reads as [Integer#valueOf] does. A line gives the four options of a
/// box or `--region` for each region, and [ArgumentOrder] refuses a line that mixes them.
@Command(
    name = "snapshot",
    description = "Fetches a snapshot of a box of chunks, or tiles of regions, from a server.",
    preprocessor = ArgumentOrder.FetchSnapshotArguments.class)
final class FetchSnapshotCommand implements SiteCommand {
  @Option(
      names = "--servers",
      required = true,
      paramLabel = "<file>",
      description = "The servers.json, relative to the site.")
  String servers;

  @Option(
      names = "--server",
      required = true,
      paramLabel = "<name>",
      description = "The server of servers.json to fetch from.")
  String server;

  @Option(
      names = "--dimension",
      required = true,
      paramLabel = "<id>",
      description = "The dimension of the box or the regions.")
  String dimension;

  // The four options of a box are all given or none is, which ArgumentOrder sees to, so a line that
  // gives regions leaves them as they are and never reads them.
  @Option(names = "--cx", paramLabel = "<chunk>", description = "The x of the box's first chunk.")
  int cx;

  @Option(names = "--cz", paramLabel = "<chunk>", description = "The z of the box's first chunk.")
  int cz;

  @Option(
      names = "--count-x",
      paramLabel = "<chunks>",
      description = "How many chunks the box spans along x.")
  int countX;

  @Option(
      names = "--count-z",
      paramLabel = "<chunks>",
      description = "How many chunks the box spans along z.")
  int countZ;

  @Option(
      names = "--region",
      // One value after each `--region`, so the next option is never read as a region.
      arity = "1",
      paramLabel = "<region>",
      converter = Form.ChunkRegion.class,
      description = "A region of chunks to fetch as tiles: cx,cz,count-x,count-z, repeatable")
  List<Region> regions = new ArrayList<>();

  @Option(
      names = "--resume",
      description = "Ask only for the tiles the journal of this fetch does not list.")
  boolean resume;

  /// The cause of a usage error that only the whole command line shows: regions that share a chunk,
  /// or that cut into more tiles than a fetch takes.
  @Override
  public Optional<UsageCause> usage() {
    return Engine.areFetchRegions(regions)
        ? Optional.empty()
        : Optional.of(UsageCause.INVALID_VALUE);
  }

  @Override
  public ExitCode run(Path site, EventSink events) {
    var engine = new Engine(site);
    if (regions.isEmpty()) {
      var box = new SnapshotBox(dimension, cx, cz, countX, countZ);
      return FetchCommand.run(
          events,
          "snapshot",
          server,
          () -> described(engine, engine.fetchSnapshot(servers, server, box)));
    }

    var tiles = new TileFetch(dimension, regions, resume);
    return FetchCommand.run(
        events,
        "snapshot",
        server,
        () ->
            described(
                engine,
                engine.fetchTiles(
                    servers,
                    server,
                    tiles,
                    reached ->
                        events.emit(
                            new Event.FetchProgress(
                                reached.tile(),
                                reached.path(),
                                reached.done(),
                                reached.total(),
                                reached.reused())))));
  }

  /// The event of the snapshot or manifest that was stored, with its chunks that hold no blocks
  /// when it has some.
  private static Outcome<Event.Stored> described(Engine engine, Outcome<String> fetched)
      throws EngineIoException {
    return switch (fetched) {
      case Outcome.Done<String>(var path) ->
          engine
              .chunkGaps(named(path))
              .map(gaps -> Optional.of(gaps).filter(some -> some.missing() > 0))
              .map(gaps -> new Event.Stored(path, gaps));
      case Outcome.Refused<String> refused -> refused.refusedAs();
    };
  }

  /// The digest that names a stored file, which is its file name without the extension.
  private static DigestPrefix named(String path) {
    String file = path.substring(path.lastIndexOf('/') + 1);
    return new DigestPrefix(file.substring(0, file.indexOf('.')));
  }
}
