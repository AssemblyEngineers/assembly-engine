package org.assemblyengine.sync.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.assemblyengine.sync.protocol.SnapshotChunk;

/// Turns the cells of a chunk, or its biome cells, in the order the game gives them, into a palette
/// and runs.
///
/// The palette lists each value once, in the order the cells first hold them, and two adjacent runs
/// never share a palette index.
///
/// @param <T> what a cell holds: a content for the cells, a biome id for the biome cells
final class RunEncoder<T> implements Consumer<T> {
  private final List<T> palette = new ArrayList<>();
  private final Map<T, Integer> indexes = new LinkedHashMap<>();
  private final List<SnapshotChunk.Run> runs = new ArrayList<>();
  private int currentIndex;
  private long count;

  /// The palette and runs of the cells given.
  ///
  /// @param <T> what a cell holds
  /// @param palette each value once, in the order the cells first hold them
  /// @param runs the runs that cover the cells
  record Encoded<T>(List<T> palette, List<SnapshotChunk.Run> runs) {}

  @Override
  public void accept(T cell) {
    if (count > 0 && cell.equals(palette.get(currentIndex))) {
      count++;
      return;
    }

    flush();
    Integer known = indexes.get(cell);
    if (known == null) {
      known = palette.size();
      palette.add(cell);
      indexes.put(cell, known);
    }
    currentIndex = known;
    count = 1;
  }

  /// The palette and runs of the cells given so far.
  Encoded<T> finish() {
    flush();
    return new Encoded<>(palette, runs);
  }

  /// Ends the run in progress, if there is one.
  private void flush() {
    if (count > 0) {
      runs.add(new SnapshotChunk.Run(currentIndex, count));
    }
    count = 0;
  }
}
