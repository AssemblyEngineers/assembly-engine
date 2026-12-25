package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.AbstractList;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Counts how often the claimants of the cells are read while the pairs are compared, since that
/// number is the same on every machine.
class SharedStretchesTest {
  private static final int CLAIMANTS = 100;
  private static final int CELLS = 1000;
  private static final int PAIRS = CLAIMANTS * (CLAIMANTS - 1) / 2;

  /// The claimants of one cell, all of them, which count each read of one.
  private static final class Counted extends AbstractList<Integer> {
    private final AtomicLong reads;

    Counted(AtomicLong reads) {
      this.reads = reads;
    }

    @Override
    public Integer get(int index) {
      reads.incrementAndGet();
      return index;
    }

    @Override
    public int size() {
      return CLAIMANTS;
    }
  }

  @Test
  void cellsWithTheSameClaimantsAreComparedOnceForEachPair() {
    var reads = new AtomicLong();
    var claimed = new TreeMap<Position, List<Integer>>(Coordinates.BOTTOM_UP);
    for (int i = 0; i < CELLS; i++) {
      claimed.put(new Position(i, 1, 0), new Counted(reads));
    }

    var shared = SharedStretches.shared(claimed, new TreeSet<>(claimed.navigableKeySet()));

    assertEquals(PAIRS, shared.size());
    // Finding the group of a cell reads its claimants a few times. Comparing them for every pair
    // reads two of them each time, which for every cell comes to some 25 times this limit.
    long limit = 4L * CELLS * CLAIMANTS;
    assertTrue(reads.get() <= limit, () -> reads.get() + " reads, where " + limit + " are enough");
  }
}
