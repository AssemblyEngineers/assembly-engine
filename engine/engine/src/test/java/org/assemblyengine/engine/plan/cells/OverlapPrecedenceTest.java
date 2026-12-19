package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.set;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.stoneAt;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Pins that elements of one design file that set the same cell resolve to the one written last, by
/// the position of its name and by nothing else, while elements of different files conflict.
class OverlapPrecedenceTest {
  private static Position at(long x) {
    return new Position(x, 0, 0);
  }

  // A `cells` element on one line of a file, covering x from `from` to `to` at y 0, z 0.
  private static Site.Element cellsAt(
      String file, int line, String name, String block, long from, long to, boolean adopts) {
    return new Site.Element(
        name, new Place.Position(file, line, 7), new Box(at(from), at(to)), block, adopts);
  }

  private static Site.Element cellsAt(
      String file, int line, String name, String block, long from, long to) {
    return cellsAt(file, line, name, block, from, to, false);
  }

  private static Lowered.Composed extensionAt(
      String file, int line, String name, Map<Position, Lowered.SetCell> cells) {
    var element =
        new Site.Extension(
            name, new Place.Position(file, line, 7), "fixture.shapes", "slab", Map.of(), Map.of());
    var sorted = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    sorted.putAll(cells);
    return PlanData.composed(element, sorted, false);
  }

  @Test
  void anElementWrittenLaterInOneFileTakesTheCellsItSharesWithAnEarlierOne() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 4);
    var doorway = cellsAt("design.ae", 9, "doorway", "minecraft:dirt", 2, 2);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), wall, doorway);

    assertEquals(
        List.of(
            write(at(0), AIR, STONE, "wall"),
            write(at(1), AIR, STONE, "wall"),
            write(at(2), AIR, DIRT, "doorway"),
            write(at(3), AIR, STONE, "wall"),
            write(at(4), AIR, STONE, "wall")),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
    assertEquals(List.of(), described(planned));
  }

  @Test
  void theElementWrittenLastWinsWhateverTheOrderOfTheNamesAndOfTheElements() {
    // `a` sorts before `z` by name, but `z` is written first, so `a` takes the cell.
    var z = cellsAt("design.ae", 1, "z", "minecraft:stone", 0, 2);
    var a = cellsAt("design.ae", 5, "a", "minecraft:dirt", 1, 1);

    CellPlanner.Planned forward = plan(PlanData.airChunk(), z, a);
    CellPlanner.Planned backward = plan(PlanData.airChunk(), a, z);

    assertEquals(
        List.of(
            write(at(0), AIR, STONE, "z"),
            write(at(1), AIR, DIRT, "a"),
            write(at(2), AIR, STONE, "z")),
        cells(forward));
    assertEquals(forward.cells(), backward.cells());
    assertEquals(forward.conflicts(), backward.conflicts());
    assertEquals(forward.findings(), backward.findings());

    // Swapping which of them is written last swaps the winner.
    var zLast = cellsAt("design.ae", 9, "z", "minecraft:stone", 0, 2);
    CellPlanner.Planned swapped = plan(PlanData.airChunk(), zLast, a);
    assertEquals(
        List.of(
            write(at(0), AIR, STONE, "z"),
            write(at(1), AIR, STONE, "z"),
            write(at(2), AIR, STONE, "z")),
        cells(swapped));
  }

  @Test
  void aLaterColumnOnTheSameLineIsLater() {
    var left =
        new Site.Element(
            "left",
            new Place.Position("design.ae", 3, 7),
            new Box(at(0), at(0)),
            "minecraft:stone",
            false);
    var right =
        new Site.Element(
            "right",
            new Place.Position("design.ae", 3, 40),
            new Box(at(0), at(0)),
            "minecraft:dirt",
            false);

    assertEquals(
        List.of(write(at(0), AIR, DIRT, "right")), cells(plan(PlanData.airChunk(), left, right)));
    assertEquals(
        List.of(write(at(0), AIR, DIRT, "right")), cells(plan(PlanData.airChunk(), right, left)));
  }

  @Test
  void ofThreeContendersTheLastWrittenWins() {
    var first = cellsAt("design.ae", 1, "first", "minecraft:stone", 0, 0);
    var last = cellsAt("design.ae", 30, "last", "minecraft:dirt", 0, 0);
    var middle = cellsAt("design.ae", 10, "middle", "minecraft:stone", 0, 0);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), middle, last, first);

    assertEquals(List.of(write(at(0), AIR, DIRT, "last")), cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void elementsOfDifferentFilesStillConflict() {
    var wall = cellsAt("wall.ae", 1, "wall", "minecraft:stone", 0, 1);
    var doorway = cellsAt("doorway.ae", 9, "doorway", "minecraft:dirt", 1, 1);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), wall, doorway);

    assertEquals(
        List.of("AE3004 structure doorway", "AE3004 structure wall"),
        described(planned).stream().sorted().toList());
    // Elements that conflict are held out, so neither writes a cell.
    assertEquals(List.of(), planned.cells());
    assertEquals(List.of(new ConflictCell(at(1), List.of("doorway", "wall"))), planned.conflicts());
  }

  @Test
  void contendersAtOnePositionHaveNoOrderAndConflict() {
    var one = cellsAt("design.ae", 4, "one", "minecraft:stone", 0, 0);
    var two = cellsAt("design.ae", 4, "two", "minecraft:dirt", 0, 0);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), one, two);

    assertEquals(List.of(new ConflictCell(at(0), List.of("one", "two"))), planned.conflicts());
  }

  @Test
  void aContenderInAnotherFileMakesTheWholeCellConflictEvenWhenTwoShareAFile() {
    var one = cellsAt("design.ae", 1, "one", "minecraft:stone", 0, 0);
    var two = cellsAt("design.ae", 5, "two", "minecraft:dirt", 0, 0);
    var other = cellsAt("other.ae", 1, "other", "minecraft:dirt", 0, 0);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), one, two, other);

    assertEquals(
        List.of(new ConflictCell(at(0), List.of("one", "other", "two"))), planned.conflicts());
  }

  @Test
  void anExtensionElementWrittenAfterACellsElementTakesItsCellAndTheReverseOrderGivesTheCells() {
    var floor = cellsAt("design.ae", 1, "floor", "minecraft:stone", 0, 1);
    Lowered.Composed gate =
        extensionAt(
            "design.ae",
            8,
            "gate",
            Map.of(at(1), CellPlannerFixtures.owned("gate", "minecraft:dirt", Map.of())));

    CellPlanner.Planned after = plan(PlanData.airChunk(), List.of(), List.of(gate), floor);

    assertEquals(
        List.of(
            write(at(0), AIR, STONE, "floor"),
            new WriteCell(
                at(1),
                AIR,
                DIRT,
                Optional.of(CellPlannerFixtures.owner("gate", "body")),
                List.of())),
        cells(after));
    assertEquals(List.of(), after.conflicts());

    Lowered.Composed earlyGate =
        extensionAt(
            "design.ae",
            1,
            "gate",
            Map.of(at(1), CellPlannerFixtures.owned("gate", "minecraft:dirt", Map.of())));
    var lateFloor = cellsAt("design.ae", 4, "floor", "minecraft:stone", 0, 1);

    CellPlanner.Planned before =
        plan(PlanData.airChunk(), List.of(), List.of(earlyGate), lateFloor);

    assertEquals(
        List.of(write(at(0), AIR, STONE, "floor"), write(at(1), AIR, STONE, "floor")),
        cells(before));
    assertEquals(List.of(), before.conflicts());
  }

  @Test
  void envelopesOfDifferentContentInOneFileResolveToTheLaterOne() {
    Lowered.Composed bank =
        extensionAt(
            "design.ae",
            2,
            "bank",
            Map.of(at(0), set("bank", "envelope", "minecraft:stone", Lowered.Standing.ENVELOPE)));
    Lowered.Composed cut =
        extensionAt(
            "design.ae",
            6,
            "cut",
            Map.of(at(0), set("cut", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE)));

    CellPlanner.Planned planned = plan(PlanData.airChunk(), List.of(), List.of(bank, cut));

    assertEquals(List.of(), planned.conflicts());
    assertEquals(
        List.of("DIRT"),
        planned.cells().stream().map(cell -> cell.to().equals(DIRT) ? "DIRT" : "?").toList());
  }

  @Test
  void aLaterElementOfALowerStandingDoesNotBeatAnEarlierOneOfAHigherStanding() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 0);
    Lowered.Composed hole =
        extensionAt(
            "design.ae",
            9,
            "hole",
            Map.of(at(0), set("hole", "earth", "minecraft:air", Lowered.Standing.AIR)));

    CellPlanner.Planned planned = plan(PlanData.airChunk(), List.of(), List.of(hole), wall);

    assertEquals(List.of(write(at(0), AIR, STONE, "wall")), cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void airContendersStillGoToTheFirstByNameWhateverTheOrderInTheFile() {
    Lowered.Composed beta =
        extensionAt(
            "design.ae",
            1,
            "beta",
            Map.of(at(0), set("beta", "earth", "minecraft:air", Lowered.Standing.AIR)));
    Lowered.Composed alpha =
        extensionAt(
            "design.ae",
            9,
            "alpha",
            Map.of(at(0), set("alpha", "earth", "minecraft:air", Lowered.Standing.AIR)));

    CellPlanner.Planned planned = plan(stoneAt(0, 1), List.of(), List.of(beta, alpha));

    // `alpha` is written last, but the first by name takes air as it always has.
    assertEquals(1, planned.cells().size());
    assertEquals(
        Optional.of(CellPlannerFixtures.owner("alpha", "earth")),
        planned.cells().getFirst().owner());
  }

  @Test
  void anElementThatLosesEveryCellIsLeftWithoutAFindingWhileTheWinnerIsToBeWritten() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 1);
    var cover = cellsAt("design.ae", 5, "cover", "minecraft:dirt", 0, 1);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), wall, cover);

    assertEquals(
        List.of(write(at(0), AIR, DIRT, "cover"), write(at(1), AIR, DIRT, "cover")),
        cells(planned));
    assertEquals(List.of(), described(planned));
  }

  @Test
  void anElementThatLosesEveryCellToWinnersAlreadyInPlaceHasNothingWritten() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:dirt", 0, 1);
    var cover = cellsAt("design.ae", 5, "cover", "minecraft:stone", 0, 1);

    CellPlanner.Planned planned = plan(stoneAt(0, 2), wall, cover);

    assertEquals(List.of(), planned.cells());
    assertEquals(
        List.of("AE5007 nothing_written wall", "AE5007 nothing_written cover"), described(planned));
  }

  @Test
  void anAdoptingElementConfirmsOnlyTheCellsItTakes() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 4, true);
    var doorway = cellsAt("design.ae", 9, "doorway", "minecraft:dirt", 2, 2);

    CellPlanner.Planned planned = plan(stoneAt(0, 5), wall, doorway);

    assertEquals(
        List.of(at(0), at(1), at(3), at(4)),
        planned.confirms().stream().map(ConfirmCell::at).toList());
    assertEquals(List.of(write(at(2), STONE, DIRT, "doorway")), cells(planned));
  }

  @Test
  void anAdoptingElementThatLosesEveryCellConfirmsNoneAndHasNothingWrittenWhenWinnersAreInPlace() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 1, true);
    var cover = cellsAt("design.ae", 5, "cover", "minecraft:stone", 0, 1);

    CellPlanner.Planned planned = plan(stoneAt(0, 2), wall, cover);

    assertEquals(List.of(), planned.confirms());
    assertEquals(
        List.of("AE5007 nothing_written wall", "AE5007 nothing_written cover"), described(planned));
  }

  @Test
  void aCellsElementGetsItsOwnerUnderTheBaseRole() {
    var wall = cellsAt("design.ae", 1, "wall", "minecraft:stone", 0, 0);
    var doorway = cellsAt("design.ae", 2, "doorway", "minecraft:dirt", 0, 0);

    CellPlanner.Planned planned = plan(PlanData.airChunk(), wall, doorway);

    assertEquals(
        Optional.of(new PlanCell.Owner("doorway", PlanCell.Role.BASE)),
        planned.cells().getFirst().owner());
    assertEquals(List.of(), planned.cells().getFirst().coOwners());
  }
}
