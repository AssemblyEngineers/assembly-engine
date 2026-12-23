package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Pins the geometry a terminal is judged by: the cell one step toward a side, and whether a cell
/// is one a profile reaches along a path, which must agree with the cells the sweep lays inside
/// bounds that hold them all.
class CellGeometryTest {
  private static final Part PART =
      Part.of(
          new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED),
          "a",
          new BlockState("minecraft:stone", Map.of()));

  /// Bounds that hold every cell of the paths below.
  private static final CellGeometry WIDE =
      new CellGeometry(new Box(new Position(-40, -40, -40), new Position(40, 40, 40)));

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  @Test
  void theCellOneStepTowardASideMovesOneAxisByOne() {
    Position origin = at(3, 4, 5);

    assertEquals(Optional.of(at(3, 3, 5)), CellGeometry.beyond(origin, Side.DOWN));
    assertEquals(Optional.of(at(3, 5, 5)), CellGeometry.beyond(origin, Side.UP));
    assertEquals(Optional.of(at(3, 4, 4)), CellGeometry.beyond(origin, Side.NORTH));
    assertEquals(Optional.of(at(3, 4, 6)), CellGeometry.beyond(origin, Side.SOUTH));
    assertEquals(Optional.of(at(2, 4, 5)), CellGeometry.beyond(origin, Side.WEST));
    assertEquals(Optional.of(at(4, 4, 5)), CellGeometry.beyond(origin, Side.EAST));
  }

  @Test
  void aCellPastWhatALongHoldsHasNoCellBeyondIt() {
    assertEquals(Optional.empty(), CellGeometry.beyond(at(Long.MAX_VALUE, 0, 0), Side.EAST));
    assertEquals(Optional.empty(), CellGeometry.beyond(at(0, Long.MIN_VALUE, 0), Side.DOWN));
    assertEquals(
        Optional.of(at(Long.MAX_VALUE, 0, 0)),
        CellGeometry.beyond(at(Long.MAX_VALUE - 1, 0, 0), Side.EAST));
  }

  @Test
  void aCellIsLaidExactlyWhenTheSweepLaysIt() {
    var profiles =
        List.of(
            List.of(new Section(0, 0, PART)),
            List.of(new Section(0, 0, PART), new Section(1, 0, PART), new Section(-2, 3, PART)));
    var paths =
        List.of(
            List.of(at(0, 0, 0), at(7, 0, 0)),
            List.of(at(0, 0, 0), at(-6, 0, 0)),
            List.of(at(0, 0, 0), at(0, 0, 7)),
            List.of(at(2, 0, 2), at(-4, 0, -7)),
            // A diagonal that rises, with a run in x and z that ties, and a path with a turn.
            List.of(at(0, 0, 0), at(5, 3, 5)),
            List.of(at(-3, 1, 2), at(4, 6, -5)),
            List.of(at(0, 0, 0), at(6, 2, 1), at(6, 2, 8)),
            List.of(at(1, 1, 1), at(1, 1, 1), at(4, 1, 1)));

    for (List<Section> profile : profiles) {
      for (List<Position> path : paths) {
        SortedMap<Position, Integer> laid = WIDE.laid(path, profile).orElseThrow();
        var seen = new TreeSet<Position>(Coordinates.BOTTOM_UP);

        for (long x = -15; x <= 15; x++) {
          for (long y = -15; y <= 15; y++) {
            for (long z = -15; z <= 15; z++) {
              Position cell = at(x, y, z);
              assertEquals(
                  laid.containsKey(cell),
                  CellGeometry.laidAt(path, profile, cell),
                  path + " " + profile.size() + " " + cell);
              if (laid.containsKey(cell)) {
                seen.add(cell);
              }
            }
          }
        }

        assertEquals(laid.keySet(), seen, "every cell of the sweep is in the window");
      }
    }
  }

  @Test
  void aSweepFarOutsideAnyBoundsIsJudgedWithoutLayingIt() {
    // A path of a trillion cells would not fit in a list, and one cell of it is answered at once.
    List<Position> path = List.of(at(0, 0, 0), at(1_000_000_000_000L, 0, 0));
    var profile = List.of(new Section(0, 0, PART));

    assertTrue(CellGeometry.laidAt(path, profile, at(999_999_999_999L, 0, 0)));
    assertTrue(CellGeometry.laidAt(path, profile, at(1_000_000_000_000L, 0, 0)));
    assertFalse(CellGeometry.laidAt(path, profile, at(1_000_000_000_001L, 0, 0)));
    assertFalse(CellGeometry.laidAt(path, profile, at(5, 1, 0)));
  }

  // A segment's cells can be read one at a time, and each says which step it is, whichever axis the
  // segment is longest along and whichever way it runs there.
  @Test
  void eachCellOfASegmentIsAtItsOwnStep() {
    Position from = at(1, 2, 3);
    for (Position to :
        List.of(at(8, 4, 1), at(-6, 4, 1), at(2, 9, 1), at(2, -5, 1), at(2, 4, 10), at(2, 4, -4))) {
      List<Position> cells = CellGeometry.segment(from, to);
      assertEquals(BigInteger.valueOf(cells.size() - 1L), CellGeometry.steps(from, to));
      for (int i = 0; i < cells.size(); i++) {
        BigInteger step = BigInteger.valueOf(i);
        assertEquals(cells.get(i), CellGeometry.cellAt(from, to, step), "to " + to);
        assertEquals(step, CellGeometry.stepAt(from, to, cells.get(i)), "to " + to);
      }
    }
  }

  @Test
  void aSweepWithNoSectionReachesNoCell() {
    assertFalse(CellGeometry.laidAt(List.of(at(0, 0, 0), at(3, 0, 0)), List.of(), at(1, 0, 0)));
  }
}
