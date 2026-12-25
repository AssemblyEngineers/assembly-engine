package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.tallGrass;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.chunk;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.TwoCellPhysicsFixtures.plan;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConfirmCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins support dependencies of cells the plan changes.
class CellSupportDependencyTest {
  @Test
  void aWriteCellUnderABlockThePlanDoesNotWriteGetsTheSupportFindingAndKeepsItsCells() {
    var snapshot =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(0, 1, 0), PlanData.grass()));
    var floor = element("floor", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));
    var apart = element("apart", "minecraft:stone", new Position(5, 0, 5), new Position(5, 0, 5));

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), snapshot, floor, apart);

    // The grass stands on the stone `floor` clears, and `apart`, which
    // holds the support of nothing, gets no finding of that code. The grass floats once the stone
    // is
    // air, which `AE4090` finds at the element that cut it, and `apart` stands on the ground.
    assertEquals(
        List.of("AE4090 newly_floating floor", "AE5004 unwritten_dependent floor"),
        described(planned));
    assertEquals(floor.place(), planned.findings().getFirst().place());
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), STONE, AIR, "floor"),
            write(new Position(5, 0, 5), AIR, STONE, "apart")),
        planned.cells());
  }

  @Test
  void aWriteCellThatReplacesTheSupportOfABlockThePlanDoesNotWriteGetsTheFinding() {
    var snapshot =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(0, 1, 0), PlanData.grass()));
    var floor = element("floor", "minecraft:dirt", new Position(0, 0, 0), new Position(0, 0, 0));

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), snapshot, floor);

    // The registry dump does not say which blocks can hold the grass, so a support
    // the cell replaces is refused as one it removes is.
    assertEquals(List.of("AE5004 unwritten_dependent floor"), described(planned));
    assertEquals(List.of(write(new Position(0, 0, 0), STONE, DIRT, "floor")), planned.cells());
  }

  @Test
  void aBlockThatAnyElementOfThePlanWritesNeedsNoSupportFromTheSnapshot() {
    var snapshot =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(0, 1, 0), PlanData.grass()));
    var floor = element("floor", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));
    var tuft = element("tuft", "minecraft:air", new Position(0, 1, 0), new Position(0, 1, 0));
    var both = element("both", "minecraft:air", new Position(0, 0, 0), new Position(0, 1, 0));

    // The grass is a write cell of the plan, whether its own element writes it or
    // the element that writes its support does.
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), STONE, AIR, "floor"),
            write(new Position(0, 1, 0), PlanData.grass(), AIR, "tuft")),
        cells(plan(PlanData.supported(), Map.of(), snapshot, floor, tuft)));
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), STONE, AIR, "both"),
            write(new Position(0, 1, 0), PlanData.grass(), AIR, "both")),
        cells(plan(PlanData.supported(), Map.of(), snapshot, both)));
  }

  @Test
  void aBlockAnElementAdoptsInPlaceIsNotWrittenSoItsSupportStillGetsTheFinding() {
    var snapshot =
        holding(Map.of(new Position(0, 0, 0), STONE, new Position(0, 1, 0), PlanData.grass()));
    var floor = element("floor", "minecraft:air", new Position(0, 0, 0), new Position(0, 0, 0));
    var keep =
        element("keep", "minecraft:grass", new Position(0, 1, 0), new Position(0, 1, 0), true);

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), snapshot, floor, keep);

    // A confirm cell is not written, so rollback could not put the grass back if it popped. The
    // grass is cut from the ground too, so it floats, and `keep`, which adopts it and so owns it,
    // is the element it is named at. No block of anybody else is cut loose.
    assertEquals(
        List.of("AE5004 unwritten_dependent floor", "AE4091 built_in_air keep"),
        described(planned));
    assertEquals(
        List.of(new Position(0, 1, 0)), planned.confirms().stream().map(ConfirmCell::at).toList());
    assertEquals(List.of(write(new Position(0, 0, 0), STONE, AIR, "floor")), planned.cells());
  }

  @Test
  void aSupportBesideOrAboveCountsAndANeighborThatIsNotTheSupportDoesNot() {
    // The lever on the wall hangs on the cell south of it, and the lantern on the cell above it.
    var snapshot =
        holding(
            Map.of(
                new Position(1, 1, 1), PlanData.lever("wall", "north"),
                new Position(1, 1, 2), STONE,
                new Position(3, 1, 1), PlanData.lantern(true),
                new Position(3, 2, 1), STONE,
                new Position(1, 1, 0), STONE,
                new Position(3, 0, 1), STONE));
    var wall = element("wall", "minecraft:air", new Position(1, 1, 2), new Position(1, 1, 2));
    var ceiling = element("ceiling", "minecraft:air", new Position(3, 2, 1), new Position(3, 2, 1));
    var front = element("front", "minecraft:air", new Position(1, 1, 0), new Position(1, 1, 0));
    var under = element("under", "minecraft:air", new Position(3, 0, 1), new Position(3, 0, 1));

    CellPlanner.Planned planned =
        plan(PlanData.supported(), Map.of(), snapshot, wall, ceiling, front, under);

    // The lantern stood on the ground through the stone `under` clears, so it floats now, and the
    // lowest write cell beside it is `under`'s. The lever and the stones around it
    // float in the snapshot already, at y 1 over air, so the plan cuts nothing loose there.
    assertEquals(
        List.of(
            "AE5004 unwritten_dependent ceiling",
            "AE4090 newly_floating under",
            "AE5004 unwritten_dependent wall"),
        described(planned));
    assertEquals(4, planned.cells().size());
  }

  @Test
  void aSupportToTheEastWestOrNorthOfTheBlockCounts() {
    // A lever facing west hangs on the cell east of it, one facing east on the cell west of it, and
    // one facing south on the cell north of it, so the write cell has its dependent to the west,
    // to the east and to the south.
    var snapshot =
        holding(
            Map.of(
                new Position(5, 1, 5),
                PlanData.lever("wall", "west"),
                new Position(6, 1, 5),
                STONE,
                new Position(9, 1, 5),
                PlanData.lever("wall", "east"),
                new Position(8, 1, 5),
                STONE,
                new Position(5, 1, 9),
                PlanData.lever("wall", "south"),
                new Position(5, 1, 8),
                STONE));
    var east = element("east", "minecraft:air", new Position(6, 1, 5), new Position(6, 1, 5));
    var west = element("west", "minecraft:air", new Position(8, 1, 5), new Position(8, 1, 5));
    var north = element("north", "minecraft:air", new Position(5, 1, 8), new Position(5, 1, 8));

    CellPlanner.Planned planned = plan(PlanData.supported(), Map.of(), snapshot, east, west, north);

    assertEquals(
        List.of(
            "AE5004 unwritten_dependent east",
            "AE5004 unwritten_dependent north",
            "AE5004 unwritten_dependent west"),
        described(planned));
  }

  @Test
  void aCellTheSnapshotGivesNoContentHasNoSupportToLose() {
    // The cell above the top layer is outside the snapshot's height, and the cell east of the
    // chunk is in a chunk it did not read.
    var snapshot =
        PlanData.snapshot(
            0,
            0,
            2,
            1,
            List.of(
                chunk(0, 0, Map.of(new Position(0, 15, 0), STONE, new Position(15, 0, 0), STONE)),
                PlanData.unsafe(1, 0)));
    var top = element("top", "minecraft:air", new Position(0, 15, 0), new Position(0, 15, 0));
    var edge = element("edge", "minecraft:air", new Position(15, 0, 0), new Position(15, 0, 0));

    assertEquals(
        List.of(
            write(new Position(15, 0, 0), STONE, AIR, "edge"),
            write(new Position(0, 15, 0), STONE, AIR, "top")),
        cells(plan(PlanData.supported(), Map.of(), snapshot, top, edge)));
  }

  @Test
  void anExtensionElementThatClearsASupportGetsTheFindingAtItsName() {
    var snapshot =
        holding(Map.of(new Position(2, 0, 2), STONE, new Position(2, 1, 2), tallGrass("lower")));
    Lowered.Composed pit =
        composed("pit", Map.of(new Position(2, 0, 2), owned("pit", "minecraft:air", Map.of())));

    CellPlanner.Planned planned = plan(snapshot, List.of(), List.of(pit));

    // The tall grass floats once the stone is air, and `pit` is the element that cut it.
    assertEquals(
        List.of("AE4090 newly_floating pit", "AE5004 unwritten_dependent pit"), described(planned));
    assertEquals(pit.element().place(), planned.findings().getFirst().place());
    assertEquals(1, planned.cells().size());
  }
}
