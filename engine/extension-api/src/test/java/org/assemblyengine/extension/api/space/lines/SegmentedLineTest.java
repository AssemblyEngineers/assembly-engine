package org.assemblyengine.extension.api.space.lines;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks the cells a segmented line gives inside a box against every cell of the line read one at
/// a time and kept when it lies in the box, for segments running each way in x, in y and in z, and
/// for boxes that cut them anywhere, on a face, or not at all.
class SegmentedLineTest {
  private static List<Position> corners(long... coordinates) {
    var corners = new ArrayList<Position>();
    for (int i = 0; i < coordinates.length; i += 3) {
      corners.add(new Position(coordinates[i], coordinates[i + 1], coordinates[i + 2]));
    }

    return corners;
  }

  /// The places of the line's cells whose x and z lie in the box, by the read of every cell.
  private static Set<Position> walked(
      List<Position> corners, long across, long minX, long maxX, long minZ, long maxZ) {
    var kept = new TreeSet<Position>();
    SegmentedLine.cursor(corners, across)
        .forEachRemaining(cell -> {
          Position at = cell.cell().at();
          if (at.x() >= minX && at.x() <= maxX && at.z() >= minZ && at.z() <= maxZ) {
            kept.add(at);
          }
        });
    return kept;
  }

  private static void checked(
      List<Position> corners, long across, long minX, long maxX, long minZ, long maxZ) {
    var within = new TreeSet<Position>();
    SegmentedLine.within(corners, across, minX, maxX, minZ, maxZ, within::add);
    assertEquals(
        walked(corners, across, minX, maxX, minZ, maxZ),
        within,
        corners
            + " across "
            + across
            + " in x "
            + minX
            + ".."
            + maxX
            + ", z "
            + minZ
            + ".."
            + maxZ);
  }

  /// Every box whose faces lie at the line's own coordinates and one past them, so that each face
  /// falls on a cell, just short of one, and just past one, on each side of each segment.
  private static void checkedInEveryBox(List<Position> corners, long across) {
    var xs = new TreeSet<Long>();
    var zs = new TreeSet<Long>();
    SegmentedLine.cursor(corners, across)
        .forEachRemaining(cell -> {
          Position at = cell.cell().at();
          for (long d = -1; d <= 1; d++) {
            xs.add(at.x() + d);
            zs.add(at.z() + d);
          }
        });
    for (long minX : xs) {
      for (long maxX : xs.tailSet(minX)) {
        checked(corners, across, minX, maxX, zs.first(), zs.last());
      }
    }
    for (long minZ : zs) {
      for (long maxZ : zs.tailSet(minZ)) {
        checked(corners, across, xs.first(), xs.last(), minZ, maxZ);
      }
    }
  }

  // One segment for each way a segment runs in plan, rising and falling in y, each read at offsets
  // on both sides, with boxes cut at every coordinate of its cells.
  @Test
  void aBoxCuttingASegmentRunningAnyWayHoldsTheCellsOfTheWalkInsideIt() {
    long[][] ways = {
      {7, 0}, {-7, 0}, {0, 7}, {0, -7}, {6, 4}, {-6, 4}, {6, -4}, {-6, -4}, {3, 8}, {-3, -8}
    };
    for (long[] way : ways) {
      for (long rise : new long[] {-3, 0, 3}) {
        for (long across = -2; across <= 2; across++) {
          checkedInEveryBox(corners(0, 5, 0, way[0], 5 + rise, way[1]), across);
        }
      }
    }
  }

  // The sweep whose falling segment a reading of z as always rising lost a hole beside.
  @Test
  void aBoxCuttingTheFallingLegOfASweepHoldsTheCellsOfTheWalkInsideIt() {
    var corners = corners(9, 2, 1, 1, 4, 14, 8, 7, 2);
    for (long across = 0; across <= 3; across++) {
      checkedInEveryBox(corners, across);
    }
    for (long across = 1; across <= 2; across++) {
      for (long r = 0; r <= 4; r++) {
        checked(corners, across, 8 - r, 8 + r, 2 - r, 2 + r);
      }
    }
  }

  @Test
  void aBoxCuttingRandomPathsHoldsTheCellsOfTheWalkInsideIt() {
    var random = new Random(295);
    for (int t = 0; t < 3000; t++) {
      int count = 2 + random.nextInt(4);
      long[] coordinates = new long[count * 3];
      for (int i = 0; i < coordinates.length; i++) {
        coordinates[i] = random.nextInt(25) - 12L;
      }
      var corners = corners(coordinates);
      long across = random.nextInt(7) - 3L;
      for (int b = 0; b < 8; b++) {
        long x0 = random.nextInt(31) - 15L;
        long x1 = random.nextInt(31) - 15L;
        long z0 = random.nextInt(31) - 15L;
        long z1 = random.nextInt(31) - 15L;
        checked(
            corners,
            across,
            Math.min(x0, x1),
            Math.max(x0, x1),
            Math.min(z0, z1),
            Math.max(z0, z1));
      }
    }
  }
}
