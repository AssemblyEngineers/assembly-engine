package org.assemblyengine.cli;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.SnapshotBox;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.UsageCause;
import org.assemblyengine.engine.layout.WorldView;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/// `ae fetch snapshot`: fetches a snapshot of a box of chunks from a server of `servers.json` and
/// stores it in the site, or fetches the tiles of some regions in one stream, stores each as a
/// snapshot and writes the manifest that lists them. The coordinates and counts of the box are
/// whole numbers, which picocli reads as [Integer#valueOf] does. A line gives the four options of a
/// box or `--region` for each region, and [ArgumentOrder] refuses a line that mixes them.
@Command(
    name = "snapshot",
    description = {
      "Fetches a snapshot of a box of chunks, or tiles of regions, from a server.",
      ServerSetup.HELP
    },
    preprocessor = ArgumentOrder.FetchSnapshotArguments.class)
final class FetchSnapshotCommand implements SiteCommand {
  @Option(
      names = "--servers",
      required = true,
      paramLabel = "<file>",
      description = "The path to servers.json relative to the world root.")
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
  public Optional<Refusal> usage(UsageText.Typed line) {
    return Engine.areFetchRegions(regions)
        ? Optional.empty()
        : Optional.of(
            Refusal.of(
                UsageCause.INVALID_VALUE,
                UsageText.of(
                    "The regions of `--region` are not accepted together.",
                    "No chunk may be in two of them, and together they cover at most 4096 tiles.")));
  }

  @Override
  public ExitCode run(Path site, EventSink events) {
    return WorldCommand.runSettlement(site, events, layout -> fetch(layout, events));
  }

  /// A single box and tiled requests share the selected world's snapshot store.
  private ExitCode fetch(WorldView layout, EventSink events) {
    if (regions.isEmpty()) {
      var box = new SnapshotBox(dimension, cx, cz, countX, countZ);
      return FetchCommand.run(
          events,
          "snapshot",
          server,
          () -> described(Engine.fetchSnapshot(layout, servers, server, box)));
    }

    var tiles = new TileFetch(dimension, regions, resume);
    return FetchCommand.run(
        events,
        "snapshot",
        server,
        () ->
            described(
                Engine.fetchTiles(
                    layout,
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
  private static Outcome<Event.Stored> described(Outcome<FetchedSnapshot> fetched) {
    return fetched.map(snapshot ->
        new Event.Stored(
            snapshot.path(), Optional.of(snapshot.gaps()).filter(some -> some.missing() > 0)));
  }
}
