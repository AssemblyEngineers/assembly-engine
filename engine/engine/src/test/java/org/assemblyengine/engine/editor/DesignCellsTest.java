package org.assemblyengine.engine.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/// Pins how design cells are cut to a region: a run keeps the part inside, whole rows outside go,
/// and the cut runs stay in order and stay maximal.
class DesignCellsTest {
  private static DesignCells.Owned stone(long x, long y, long z, long length) {
    return new DesignCells.Owned(
        x,
        y,
        z,
        length,
        DesignCells.Role.WRITE,
        "minecraft:stone",
        Map.of(),
        "floor",
        false,
        false);
  }

  @Test
  void aRunIsCutToTheXRangeOfTheRegionOnBothEnds() {
    var cells = new DesignCells(List.of(stone(2, 0, 0, 10)));

    var cut = cells.within(new DesignCells.Region(4, 0, 0, 7, 0, 0));

    assertEquals(List.of(stone(4, 0, 0, 4)), cut.runs());
  }

  @Test
  void aRunInsideTheRegionIsKeptWhole() {
    var cells = new DesignCells(List.of(stone(2, 0, 0, 3)));

    assertEquals(cells, cells.within(new DesignCells.Region(2, 0, 0, 4, 0, 0)));
  }

  @Test
  void aRunTouchingTheRegionAtOneCellKeepsThatCell() {
    var cells = new DesignCells(List.of(stone(0, 0, 0, 3), stone(10, 0, 0, 3)));

    var cut = cells.within(new DesignCells.Region(2, 0, 0, 10, 0, 0));

    assertEquals(List.of(stone(2, 0, 0, 1), stone(10, 0, 0, 1)), cut.runs());
  }

  @Test
  void aRunOutsideTheRegionOnYOrZIsLeftOutOnEachSide() {
    var cells =
        new DesignCells(
            List.of(
                stone(0, 0, 0, 2),
                stone(0, 1, 0, 2),
                stone(0, 1, 1, 2),
                stone(0, 1, 2, 2),
                stone(0, 2, 2, 2)));

    var cut = cells.within(new DesignCells.Region(0, 1, 1, 1, 1, 1));

    assertEquals(List.of(stone(0, 1, 1, 2)), cut.runs());
  }

  @Test
  void aConflictIsCutLikeAnyRun() {
    var conflict = new DesignCells.Conflict(0, 0, 0, 5, List.of("a", "b"));

    var cut = new DesignCells(List.of(conflict)).within(new DesignCells.Region(1, 0, 0, 2, 0, 0));

    assertEquals(List.of(new DesignCells.Conflict(1, 0, 0, 2, List.of("a", "b"))), cut.runs());
  }

  @Test
  void aRunIsContinuedOnlyByTheNextCellOfTheSameRowThatAgreesInEverythingButItsPlace() {
    var run = stone(0, 0, 0, 2);

    assertTrue(run.continuedBy(stone(2, 0, 0, 1)));
    assertFalse(run.continuedBy(stone(3, 0, 0, 1)), "gap");
    assertFalse(run.continuedBy(stone(2, 1, 0, 1)), "different y");
    assertFalse(run.continuedBy(stone(2, 0, 1, 1)), "different z");
    // Keep the block constant here so only the role can distinguish the cells.
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.CLEAR, "minecraft:stone", Map.of(), "floor", false, false)),
        "different role");
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.WRITE, "minecraft:dirt", Map.of(), "floor", false, false)),
        "different block");
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.WRITE, "minecraft:stone", Map.of(), "road", false, false)),
        "different owner");
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.WRITE, "minecraft:stone", Map.of(), "floor", true, false)),
        "held");
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.WRITE, "minecraft:stone", Map.of(), "floor", false, true)),
        "in place");
    assertFalse(
        run.continuedBy(
            adjacentCell(
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of("facing", "north"),
                "floor",
                false,
                false)),
        "different properties");
    assertFalse(
        run.continuedBy(new DesignCells.Conflict(2, 0, 0, 1, List.of("a", "b"))), "conflict");
  }

  private static DesignCells.Owned adjacentCell(
      DesignCells.Role role,
      String block,
      Map<String, String> properties,
      String owner,
      boolean held,
      boolean inPlace) {
    return new DesignCells.Owned(2, 0, 0, 1, role, block, properties, owner, held, inPlace);
  }

  @Test
  void aConflictIsContinuedOnlyByTheSameContenders() {
    var run = new DesignCells.Conflict(0, 0, 0, 1, List.of("a", "b"));

    assertEquals(true, run.continuedBy(new DesignCells.Conflict(1, 0, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 0, 0, 1, List.of("a", "c"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(2, 0, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 1, 0, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(new DesignCells.Conflict(1, 0, 1, 1, List.of("a", "b"))));
    assertEquals(false, run.continuedBy(stone(1, 0, 0, 1)));
  }

  @Test
  void aRegionWhoseMinimumIsPastItsMaximumOnAnAxisIsRefused() {
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(1, 0, 0, 0, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(0, 1, 0, 0, 0, 0));
    assertThrows(IllegalArgumentException.class, () -> new DesignCells.Region(0, 0, 1, 0, 0, 0));
  }
}
