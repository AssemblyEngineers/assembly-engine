package org.assemblyengine.sync.protocol;

import java.math.BigInteger;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.RandomAccess;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;

/// Immutable run pairs. A whole tile can hold millions of pairs, so only the two primitive arrays
/// grow with their number. The list view preserves the snapshot model's value semantics.
public final class SnapshotRuns {
  private final int[] indices;
  private final long[] counts;

  private SnapshotRuns(int size) {
    indices = new int[size];
    counts = new long[size];
  }

  /// Collects the indexed pairs without creating an object per run.
  public static SnapshotRuns of(int size, IntUnaryOperator index, IntToLongFunction count) {
    var runs = new SnapshotRuns(size);
    for (int i = 0; i < size; i++) {
      runs.indices[i] = index.applyAsInt(i);
      runs.counts[i] = count.applyAsLong(i);
    }
    return runs;
  }

  /// Takes an independent copy unless the pairs are already immutable primitive storage.
  public static SnapshotRuns copyOf(List<SnapshotChunk.Run> source) {
    if (source instanceof View view) return view.runs;
    var runs = new SnapshotRuns(source.size());
    int i = 0;
    for (SnapshotChunk.Run run : source) {
      runs.indices[i] = run.paletteIndex();
      runs.counts[i++] = run.count();
    }
    return runs;
  }

  /// The palette index of the given run.
  public int paletteIndex(int run) {
    return indices[run];
  }

  /// The number of cells covered by the given run.
  public long count(int run) {
    return counts[run];
  }

  /// The number of run pairs.
  public int size() {
    return indices.length;
  }

  /// The exact covered cell count, including heights past the range of a signed long.
  public BigInteger covered() {
    long partial = 0;
    BigInteger total = BigInteger.ZERO;
    for (long count : counts) {
      if (count > Long.MAX_VALUE - partial) {
        total = total.add(BigInteger.valueOf(partial));
        partial = 0;
      }
      partial += count;
    }
    return total.add(BigInteger.valueOf(partial));
  }

  /// A list view for consumers that read whole run pairs.
  List<SnapshotChunk.Run> asList() {
    return new View(this);
  }

  /// Exposes the two arrays as one immutable sequence without retaining run objects.
  private static final class View extends AbstractList<SnapshotChunk.Run> implements RandomAccess {
    private final SnapshotRuns runs;

    private View(SnapshotRuns runs) {
      this.runs = runs;
    }

    @Override
    public int size() {
      return runs.size();
    }

    @Override
    public SnapshotChunk.Run get(int index) {
      return new SnapshotChunk.Run(runs.paletteIndex(index), runs.count(index));
    }
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof SnapshotRuns runs
        && Arrays.equals(indices, runs.indices)
        && Arrays.equals(counts, runs.counts);
  }

  @Override
  public int hashCode() {
    return 31 * Arrays.hashCode(indices) + Arrays.hashCode(counts);
  }

  @Override
  public String toString() {
    return asList().toString();
  }
}
