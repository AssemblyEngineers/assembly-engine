package org.assemblyengine.engine.solve;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import org.assemblyengine.engine.solve.CapturedSolverInputs.Cell;
import org.junit.jupiter.api.Test;

/// A large edit keys its maps by cells, so the cells of a solid volume must not share hash codes.
class CapturedCellTest {
  private static final int SIDE = 64;
  private static final int LAYERS = 16;
  private static final double LEAST_DISTINCT_SHARE = 0.99;

  @Test
  void cellsOfASolidVolumeSpreadOverHashCodes() {
    var codes = new HashSet<Integer>();
    for (int x = 0; x < SIDE; x++) {
      for (int y = 0; y < LAYERS; y++) {
        for (int z = 0; z < SIDE; z++) {
          codes.add(new Cell(x, y, z).hashCode());
        }
      }
    }

    int cells = SIDE * LAYERS * SIDE;
    assertTrue(
        codes.size() >= cells * LEAST_DISTINCT_SHARE,
        () -> cells + " cells have only " + codes.size() + " hash codes");
  }
}
