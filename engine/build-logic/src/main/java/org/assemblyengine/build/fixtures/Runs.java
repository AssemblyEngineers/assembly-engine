package org.assemblyengine.build.fixtures;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import tools.jackson.databind.JsonNode;

/// The cells of a box cut into runs: in the order y ascending, then z, then x, a run is a maximal
/// sequence of cells of one row with consecutive x that are all unknown or all hold equal content.
/// The palette lists the contents in the order of the first run that holds each.
final class Runs {
  /// A run: the content of its cells or none for unknown, and its first and last cell.
  record Run(QueryView.Content content, long[] from, long[] to) {}

  private final List<Run> runs = new ArrayList<>();
  private final List<QueryView.Content> palette = new ArrayList<>();
  private final Set<String> facts = new TreeSet<>();
  private final Set<String> chunks = new TreeSet<>();
  private long unknown;

  private Runs() {}

  /// Cuts the box. With `zFirst` the rows are taken z before y, which the contract does not do: it
  /// gives the palette the other order would give, so that a case can show the order matters.
  static Runs cut(QueryView view, BigInteger[] min, BigInteger[] max, boolean zFirst) {
    var runs = new Runs();
    long[] low = {min[0].longValueExact(), min[1].longValueExact(), min[2].longValueExact()};
    long[] high = {max[0].longValueExact(), max[1].longValueExact(), max[2].longValueExact()};
    if (zFirst) {
      for (long z = low[2]; z <= high[2]; z++) {
        for (long y = low[1]; y <= high[1]; y++) {
          runs.row(view, low[0], high[0], y, z);
        }
      }
    } else {
      for (long y = low[1]; y <= high[1]; y++) {
        for (long z = low[2]; z <= high[2]; z++) {
          runs.row(view, low[0], high[0], y, z);
        }
      }
      runs.paletteFacts(view);
    }
    return runs;
  }

  List<Run> runs() {
    return runs;
  }

  List<QueryView.Content> palette() {
    return palette;
  }

  long unknown() {
    return unknown;
  }

  Set<String> facts() {
    return facts;
  }

  /// The count of tiles, of a manifest's `tiles`, that hold a chunk of a known cell of the box.
  long tilesTouched(JsonNode tiles) {
    long touched = 0;
    for (JsonNode tile : tiles) {
      JsonNode box = tile.path("box");
      boolean holds = false;
      for (long z = box.path("cz").asLong();
          z < box.path("cz").asLong() + box.path("count_z").asLong();
          z++) {
        for (long x = box.path("cx").asLong();
            x < box.path("cx").asLong() + box.path("count_x").asLong();
            x++) {
          holds |= chunks.contains(x + "," + z);
        }
      }
      touched += holds ? 1 : 0;
    }
    return touched;
  }

  // One row: the cells from x to xEnd at this y and z, cut into runs.
  private void row(QueryView view, long x, long xEnd, long y, long z) {
    QueryView.Content before = runs.isEmpty() ? null : runs.getLast().content();
    QueryView.Content first = x <= xEnd || before != null ? view.at(x, y, z).orElse(null) : null;
    if (before != null && before.equals(first)) {
      facts.add("run-row-break");
    }

    long start = x;
    QueryView.Content current = null;
    for (long at = x; at <= xEnd; at++) {
      QueryView.Content cell = at == x ? first : view.at(at, y, z).orElse(null);
      if (cell == null) {
        observeUnknown(view, at, y, z);
      } else {
        observeKnown(view, at, y, z, cell);
      }

      if (at > x && !Objects.equals(current, cell)) {
        close(start, at - 1, y, z, current);
        start = at;
      }
      current = cell;
    }
    close(start, xEnd, y, z, current);
  }

  private void observeUnknown(QueryView view, long x, long y, long z) {
    unknown++;
    String reason = view.why(x, y, z);
    facts.add("unknown-" + reason);
    // A top layer worked out from the height alone is right only when the lowest y is zero.
    if (reason.equals("above") && view.minY() != 0) {
      facts.add("unknown-above-low-floor");
    }
    // A division that rounds toward zero would put a cell of a negative column in the chunk
    // next to it, which a known neighbor shows.
    if ((x < 0 || z < 0) && view.hasChunk(x / 16, z / 16)) {
      facts.add("unknown-negative-neighbor");
    }
  }

  private void observeKnown(QueryView view, long x, long y, long z, QueryView.Content content) {
    long cx = Math.floorDiv(x, 16);
    long cz = Math.floorDiv(z, 16);
    chunks.add(cx + "," + cz);
    // A remainder that drops the sign would read the mirrored cell of the chunk. Only a
    // different position can show that the mirrored cell holds something else.
    long mirroredX = cx * 16 + Math.abs(x % 16);
    long mirroredZ = cz * 16 + Math.abs(z % 16);
    if (mirroredX != x && !content.equals(view.at(mirroredX, y, z).orElse(null))) {
      facts.add("known-negative-x-differs");
    }
    if (mirroredZ != z && !content.equals(view.at(x, y, mirroredZ).orElse(null))) {
      facts.add("known-negative-z-differs");
    }
    if (y < 0) {
      facts.add("known-below-zero");
    }
  }

  private void close(long from, long to, long y, long z, QueryView.Content content) {
    if (!runs.isEmpty() && content != null) {
      Run before = runs.getLast();
      QueryView.Content last = before.content();
      boolean sameRow = before.to()[1] == y && before.to()[2] == z;
      if (sameRow
          && last != null
          && last.block().equals(content.block())
          && last.properties().equals(content.properties())) {
        facts.add("run-payload-split");
      }
    }
    if (content != null && to > from) {
      facts.add("run-in-row");
    }

    runs.add(new Run(content, new long[] {from, y, z}, new long[] {to, y, z}));
    if (content != null && !palette.contains(content)) {
      palette.add(content);
    }
  }

  // The palette of the chunk of the first known cell, against the palette of the box: the box lists
  // contents in the order its runs first hold them, and leaves out what it does not hold.
  private void paletteFacts(QueryView view) {
    for (Run run : runs) {
      if (run.content() == null) {
        continue;
      }
      List<QueryView.Content> own = view.paletteOf(run.from()[0], run.from()[2]);
      if (!palette.getFirst().equals(own.getFirst())) {
        facts.add("palette-first-use");
      }
      if (!palette.containsAll(own)) {
        facts.add("palette-unused-left-out");
      }
      return;
    }
  }
}
