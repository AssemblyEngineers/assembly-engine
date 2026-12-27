package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.core.FindingCells.Cell;
import org.assemblyengine.engine.language.SiteCheck;
import org.junit.jupiter.api.Test;

/// Pins the cells of a finding: their order, the cap, the count left out, the order of two lists,
/// and the codes that may have them.
class FindingCellsTest {
  private static final Place PLACE = new Place.Position("a.ae", 1, 7);

  private static List<Cell> row(int count) {
    var cells = new ArrayList<Cell>();
    for (int x = 0; x < count; x++) {
      cells.add(new Cell(x, 0, 0));
    }

    return cells;
  }

  @Test
  void cellsAreDistinctAndInAscendingOrderOfYThenZThenX() {
    var found = List.of(new Cell(5, 1, 0), new Cell(9, 0, 1), new Cell(1, 0, 1), new Cell(1, 0, 1));

    assertEquals(
        List.of(new Cell(1, 0, 1), new Cell(9, 0, 1), new Cell(5, 1, 0)),
        FindingCells.of(found).listed());
    assertEquals(0, FindingCells.of(found).omitted());
  }

  @Test
  void aFindingListsTheLowest16CellsAndCountsTheRest() {
    var shuffled = new ArrayList<>(row(20));
    java.util.Collections.reverse(shuffled);

    FindingCells cells = FindingCells.of(shuffled);

    assertEquals(row(16), cells.listed());
    assertEquals(4, cells.omitted());
  }

  @Test
  void exactly16CellsLeaveNoneOutAndRepeatsDoNotCount() {
    var repeated = new ArrayList<>(row(16));
    repeated.addAll(row(16));

    assertEquals(0, FindingCells.of(row(16)).omitted());
    assertEquals(0, FindingCells.of(repeated).omitted());
    assertEquals(1, FindingCells.of(row(17)).omitted());
  }

  @Test
  void aFindingOfNoCellHasNoneAndAskingForNoneGivesTheSameValue() {
    assertFalse(FindingCells.NONE.any());
    assertEquals(FindingCells.NONE, FindingCells.of(List.of()));
    assertTrue(FindingCells.of(row(1)).any());
  }

  @Test
  void cellsOutOfOrderOrOverTheCapOrWithAWrongCountAreAFault() {
    assertThrows(
        EngineFault.class,
        () -> new FindingCells(List.of(new Cell(2, 0, 0), new Cell(1, 0, 0)), 0));
    assertThrows(
        EngineFault.class,
        () -> new FindingCells(List.of(new Cell(1, 0, 0), new Cell(1, 0, 0)), 0));
    assertThrows(EngineFault.class, () -> new FindingCells(row(17), 0));
    assertThrows(EngineFault.class, () -> new FindingCells(row(3), 1));
    assertThrows(EngineFault.class, () -> new FindingCells(row(16), -1));
    assertEquals(3, new FindingCells(row(16), 3).omitted());
  }

  @Test
  void twoListsOrderCellByCellAShorterStartBeforeALongerOneAndThenByTheCountLeftOut() {
    var one = FindingCells.of(List.of(new Cell(1, 0, 0)));
    var onePlusTwo = FindingCells.of(List.of(new Cell(1, 0, 0), new Cell(2, 0, 0)));
    var other = FindingCells.of(List.of(new Cell(0, 0, 1)));

    assertTrue(FindingCells.NONE.compareTo(one) < 0);
    assertTrue(one.compareTo(onePlusTwo) < 0);
    assertTrue(onePlusTwo.compareTo(other) < 0, "z 0 before z 1 whatever comes after");
    assertTrue(FindingCells.of(row(17)).compareTo(FindingCells.of(row(18))) < 0);
    assertEquals(
        0, onePlusTwo.compareTo(FindingCells.of(List.of(new Cell(2, 0, 0), new Cell(1, 0, 0)))));
  }

  @Test
  void findingsWithOneLineComeInTheOrderOfTheirCellsAndOtherFindingsKeepTheirPlace() {
    var low = FindingCells.of(List.of(new Cell(1, 0, 0)));
    var high = FindingCells.of(List.of(new Cell(2, 0, 0)));
    Finding first = floating("d", low);
    Finding second = floating("d", high);
    Finding bare = floating("d", FindingCells.NONE);
    // A finding of another element with a higher cell stays after the lines that sort before it.
    Finding other = floating("e", FindingCells.of(List.of(new Cell(0, 0, 0))));

    assertEquals(
        List.of(bare, first, second, other),
        SiteCheck.orderedByMessage(List.of(other, second, first, bare)));
  }

  private static Finding floating(String name, FindingCells cells) {
    return new Finding.Named(Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, PLACE, name, cells);
  }

  @Test
  void onlyTheCodesWithCellsMayHaveThem() {
    var cells = FindingCells.of(row(1));

    for (Code code :
        List.of(
            Code.PHYSICAL_COMPONENT,
            Code.PLAN_SUPPORT,
            Code.PHYSICAL_FALLING,
            Code.PHYSICAL_LEAF,
            Code.RULE_EXTENSION,
            Code.RULE_FINISHED,
            Code.APPLY_NOT_PUT_BACK)) {
      assertEquals(
          cells, new Finding.Named(code, code.causes().getFirst(), PLACE, "n", cells).cells());
    }

    assertThrows(
        EngineFault.class,
        () -> new Finding.Named(Code.PHYSICAL_SEAM, Cause.OPEN_SEAM, PLACE, "n", cells));
    assertThrows(
        EngineFault.class,
        () ->
            new Finding.Named(
                Code.PLAN_CELLS, Code.PLAN_CELLS.causes().getFirst(), PLACE, "n", cells));
  }

  @Test
  void aRefusedElementsReasonIsInItsMessageAfterTheCauseInPlaceOfTheFinalFullStop() {
    var reasoned = Finding.Named.refused(PLACE, "lintel", "span must be at least 2 cells");

    assertEquals(
        "lintel cannot be lowered: refused: span must be at least 2 cells", reasoned.message());
    assertEquals(
        "lintel cannot be lowered: refused.", Finding.Named.refused(PLACE, "lintel", "").message());
    assertEquals(
        "lintel cannot be lowered: dependency.",
        new Finding.Named(Code.LOWERING, Cause.DEPENDENCY, PLACE, "lintel").message());
  }

  @Test
  void onlyARefusedLoweringOrComponentClassScanMayHaveAReason() {
    assertThrows(
        EngineFault.class,
        () ->
            new Finding.Named(
                Code.LOWERING, Cause.DEPENDENCY, PLACE, "n", FindingCells.NONE, "reason"));
    assertThrows(
        EngineFault.class,
        () ->
            new Finding.Named(
                Code.PHYSICAL_COMPONENT, Cause.NEWLY_FLOATING, PLACE, "n", FindingCells.NONE, "x"));
    assertThrows(
        EngineFault.class,
        () ->
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.MISSING,
                PLACE,
                "example.roads",
                FindingCells.NONE,
                "x"));
  }
}
