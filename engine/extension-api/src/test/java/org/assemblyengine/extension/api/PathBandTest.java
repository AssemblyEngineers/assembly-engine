package org.assemblyengine.extension.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins the records and refusals of a path's band that the comparison with the model does not: a
/// cell with no position, a list a caller cannot change, the offsets a band refuses, and a band
/// refused at its innermost offset before any line is laid.
class PathBandTest {
  private static final Path STRAIGHT =
      new Path(List.of(new Position(0, 0, 0), new Position(4, 0, 0)), List.of(0L, 0L));

  @Test
  void aBandCellNeedsAPosition() {
    assertThrows(NullPointerException.class, () -> new Path.BandCell(null, 0));
  }

  @Test
  void theCellsOfABandCannotBeChanged() {
    List<Path.BandCell> band = STRAIGHT.band(0, 1);

    assertEquals(new Path.BandCell(new Position(0, 0, 0), 0), band.getFirst());
    assertThrows(UnsupportedOperationException.class, band::clear);
  }

  @Test
  void aBandRefusesOffsetsOutOfOrderOrPastItsBound() {
    long bound = 1L << 25;
    for (long[] offsets :
        new long[][] {
          {1, 0}, {-bound - 1, 0}, {0, bound + 1}, {Long.MIN_VALUE, 0}, {0, Long.MAX_VALUE}
        }) {
      assertThrows(
          IllegalArgumentException.class,
          () -> STRAIGHT.band(offsets[0], offsets[1]),
          offsets[0] + " to " + offsets[1]);
    }

    assertEquals(5, STRAIGHT.band(bound, bound).size());
    assertEquals(5, STRAIGHT.band(-bound, -bound).size());
  }

  // The line of this path folds back too far at the offset 0 alone, and can be laid at every
  // other offset from -20 to 20. The check made before any line is laid names the offset it
  // refuses, while a line refused as it is laid does not, so the message shows that the innermost
  // offset of the band was checked before the lines either side of it were laid.
  @Test
  void aBandRefusedOnlyAtItsInnermostOffsetIsRefusedBeforeAnyLineIsLaid() {
    var path =
        new Path(
            List.of(new Position(30, 64, 0), new Position(-36, 64, 21), new Position(30, 64, 40)),
            List.of(0L, 0L, 0L),
            Path.Laying.WALKED);
    long reach = 20;
    assertTrue(!path.fitsAt(0));
    for (long across = 1; across <= reach; across++) {
      assertTrue(path.fitsAt(across) && path.fitsAt(-across), "laid at " + across);
    }

    var refused = assertThrows(IllegalArgumentException.class, () -> path.band(-reach, reach));

    assertTrue(refused.getMessage().endsWith("at an offset of 0"), refused.getMessage());
  }

  // No line column lies past the edge of what a `long` holds, so a column at that edge is joined
  // to the open columns past it and is never a hole, and a band beside the edge is its lines.
  @Test
  void aBandBesideTheEdgeOfALongIsItsLines() {
    long max = Long.MAX_VALUE;
    long min = Long.MIN_VALUE;
    List<List<Position>> edges =
        List.of(
            List.of(new Position(max - 10, 64, 0), new Position(max - 1, 64, 0)),
            List.of(new Position(max - 10, 64, 0), new Position(max, 64, 0)),
            List.of(new Position(min + 10, 64, 0), new Position(min + 1, 64, 0)),
            List.of(new Position(min + 10, 64, 0), new Position(min, 64, 0)),
            List.of(new Position(0, 64, max - 10), new Position(0, 64, max - 1)),
            List.of(new Position(0, 64, max - 10), new Position(0, 64, max)),
            List.of(new Position(0, 64, min + 10), new Position(0, 64, min + 1)),
            List.of(new Position(0, 64, min + 10), new Position(0, 64, min)));
    for (List<Position> corners : edges) {
      for (long[] offsets : new long[][] {{0, 0}, {-1, 0}, {0, 1}}) {
        assertTheLinesAlone(corners, offsets[0], offsets[1]);
      }
    }
  }

  // A line that turns back to the edge closes in two columns against it, the one at the edge and
  // the one inside. Past the edge lie open columns, so the two are joined to them and are no hole.
  @Test
  void aPocketOpenOntoTheEdgeOfALongIsNoHole() {
    long max = Long.MAX_VALUE;
    long min = Long.MIN_VALUE;
    List<List<Position>> pockets =
        List.of(
            List.of(at(max, 0), at(max - 2, 0), at(max - 2, 2), at(max, 2)),
            List.of(at(min, 0), at(min + 2, 0), at(min + 2, 2), at(min, 2)),
            List.of(at(0, max), at(0, max - 2), at(2, max - 2), at(2, max)),
            List.of(at(0, min), at(0, min + 2), at(2, min + 2), at(2, min)));
    for (List<Position> corners : pockets) {
      assertTheLinesAlone(corners, 0, 0);
    }
  }

  private static Position at(long x, long z) {
    return new Position(x, 64, z);
  }

  // The band of a segmented path is the cells of its lines, given in time.
  private static void assertTheLinesAlone(List<Position> corners, long from, long to) {
    var path =
        new Path(corners, corners.stream().map(corner -> 0L).toList(), Path.Laying.SEGMENTED);
    var lines = new TreeSet<Position>();
    for (long across = from; across <= to; across++) {
      path.cells(across).forEach(cell -> lines.add(cell.at()));
    }

    String named = corners + " from " + from + " to " + to;
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () ->
            assertEquals(
                List.copyOf(lines),
                path.band(from, to).stream().map(Path.BandCell::at).toList(),
                named),
        named);
  }
}
