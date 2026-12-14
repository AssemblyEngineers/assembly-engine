package org.assemblyengine.engine.render.raster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins traversal order independently of whether the visited cells have visible surfaces.
class CellTraversalTest {
  @Test
  void cornerTiesVisitZThenYThenXInEitherDirection() {
    var rising = new CellTraversal(new Pose.Vec(0.5, 0.5, 0.5), 3, 3, 3);
    var falling = new CellTraversal(new Pose.Vec(2.5, 2.5, 2.5), 3, 3, 3);

    // On this grid a single step changes the index by 1 for X, 9 for Y, or 3 for Z.
    // Each ordered step at a corner visits a cell, even when no distance separates the steps.
    assertEquals(List.of(0, 3, 12, 13, 16, 25, 26), visit(rising, 1, 1, 1));
    assertEquals(List.of(26, 23, 14, 13, 10, 1, 0), visit(falling, -1, -1, -1));
  }

  @Test
  void parallelRaysIncludeTheUpperWallAndRejectAMiss() {
    var atWall = new CellTraversal(new Pose.Vec(-1, 2, 0.5), 3, 2, 2);
    var aboveWall = new CellTraversal(new Pose.Vec(-1, 2.125, 0.5), 3, 2, 2);

    assertEquals(List.of(6, 7, 8), visit(atWall, 1, -0.0, 0));
    assertFalse(atWall.start(-1, 0, 0));
    assertFalse(aboveWall.start(1, -0.0, 0));
    assertEquals(List.of(6, 7, 8), visit(atWall, 1, -0.0, 0));
  }

  @Test
  void anIntersectionAtOneParameterVisitsTheTouchedCellButAnEmptyGridHasNone() {
    var grid = new CellTraversal(new Pose.Vec(-1, 1, 0.5), 3, 2, 2);
    var empty = new CellTraversal(new Pose.Vec(-1, 1, 0.5), 3, 0, 2);

    // The ray enters X and leaves Y at t = 1, at the edge of cell (0, 1, 0).
    assertEquals(List.of(6), visit(grid, 1, 1, 0));
    assertFalse(empty.start(1, -1, 0));
  }

  private static List<Integer> visit(CellTraversal traversal, double dx, double dy, double dz) {
    var visited = new ArrayList<Integer>();
    assertTrue(traversal.start(dx, dy, dz));
    do {
      assertTrue(visited.size() < traversal.cellBudget());
      visited.add(traversal.index());
    } while (traversal.advance());
    return visited;
  }
}
