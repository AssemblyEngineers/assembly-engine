package org.assemblyengine.engine.store;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.engine.command.BoxQuery;
import org.assemblyengine.engine.command.Queried;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.jspecify.annotations.Nullable;

/// Reads the cells of a box from a stored snapshot or manifest, the file a selector names, for `ae
/// query`. It reads only the files of the snapshot, through the view the planner reads cells
/// through, so a tiled snapshot gives the content its chunk gives it. It contacts no server, takes
/// no lock and writes nothing.
public final class BoxReader {
  private BoxReader() {}

  /// Answers the query, or gives the one finding that refuses it. A box of more cells than
  /// [BoxQuery#MAX_CELLS] is refused before any file is read, whatever the selector names.
  public static Outcome<Queried> read(Path site, BoxQuery query) throws EngineIoException {
    return read(new SnapshotStore(site), query);
  }

  /// Reads the selected assembly's dimension from the world store.
  public static Outcome<Queried> read(WorldView layout, BoxQuery query) throws EngineIoException {
    return read(new SnapshotStore(layout), query);
  }

  /// Rejects an oversized box before resolving the selector.
  private static Outcome<Queried> read(SnapshotStore store, BoxQuery query)
      throws EngineIoException {
    if (query.tooLarge()) {
      var refusal = new Finding.Named(Code.QUERY_SIZE, Cause.TOO_LARGE, Place.NONE, query.name());
      return new Outcome.Refused<>(List.of(refusal));
    }

    return store.loadSnapshot(query.snapshot()).map(load -> cut(load, query));
  }

  /// Takes the cells of the box in the order y, z, x and cuts them into runs along x. The
  /// coordinates are walked as longs, since a box may reach the last coordinate of an int. A cell
  /// the view gives no content is held as null, so that it never equals a content.
  private static Queried cut(SnapshotLoad load, BoxQuery query) {
    var view = new SnapshotView(load.snapshot());
    var cut = new Cut();

    for (long y = query.min().y(); y <= query.max().y(); y++) {
      for (long z = query.min().z(); z <= query.max().z(); z++) {
        long start = query.min().x();
        Content current = view.read(new Position(start, y, z)).orElse(null);
        for (long x = start + 1; x <= query.max().x(); x++) {
          Content cell = view.read(new Position(x, y, z)).orElse(null);
          if (!Objects.equals(cell, current)) {
            cut.add(current, start, x - 1, y, z);
            start = x;
            current = cell;
          }
        }
        cut.add(current, start, query.max().x(), y, z);
      }
    }

    return new Queried(
        load.snapshot().dimension(),
        "sha256:" + load.digest(),
        load.snapshot().tick(),
        query.cells().longValueExact(),
        cut.unknown,
        List.copyOf(cut.palette.keySet()),
        cut.runs);
  }

  /// The runs found so far, the contents they hold in the order of the first run that holds each,
  /// and the count of unknown cells.
  private static final class Cut {
    private final Map<Queried.Content, Integer> palette = new LinkedHashMap<>();
    private final List<Queried.Run> runs = new ArrayList<>();
    private long unknown;

    /// Adds the run of cells from `fromX` to `toX` in the row, which hold the content, or are
    /// unknown when it is null.
    void add(@Nullable Content content, long fromX, long toX, long y, long z) {
      if (content == null) {
        unknown += toX - fromX + 1;
        runs.add(new Queried.Run(OptionalInt.empty(), (int) fromX, (int) toX, (int) y, (int) z));
        return;
      }

      var listed =
          new Queried.Content(
              content.block(), new TreeMap<>(content.properties()), content.optionalPayload());
      int index = palette.computeIfAbsent(listed, _ -> palette.size());
      runs.add(new Queried.Run(OptionalInt.of(index), (int) fromX, (int) toX, (int) y, (int) z));
    }
  }
}
