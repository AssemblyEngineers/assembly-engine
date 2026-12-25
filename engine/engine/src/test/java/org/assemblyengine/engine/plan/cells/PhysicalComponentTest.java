package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.UNOWNED_AIR;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins findings for physical components newly left floating by a plan.
class PhysicalComponentTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  @Test
  void aBlockBuiltInTheAirGetsTheFindingAtItsElementAndKeepsItsCells() {
    var ledge = element("ledge", "minecraft:stone", new Position(4, 5, 4), new Position(5, 5, 4));

    CellPlanner.Planned planned = plan(AIR_ONLY, ledge);

    // One finding for the one component, at the element's place.
    assertEquals(List.of("AE4091 built_in_air ledge"), described(planned));
    assertEquals(ledge.place(), planned.findings().getFirst().place());
    assertEquals(2, planned.cells().size());
  }

  @Test
  void aBlockOnTheLowestLayerOfTheSnapshotStandsOnGround() {
    var floor = element("floor", "minecraft:stone", new Position(4, 0, 4), new Position(5, 0, 4));

    assertEquals(List.of(), plan(AIR_ONLY, floor).findings());
  }

  @Test
  void aBlockBuiltOnTerrainTheSnapshotHoldsStandsOnIt() {
    var snapshot = holding(Map.of(new Position(4, 0, 4), STONE, new Position(4, 1, 4), STONE));
    var cap = element("cap", "minecraft:dirt", new Position(4, 2, 4), new Position(4, 2, 4));

    assertEquals(List.of(), plan(snapshot, cap).findings());
  }

  @Test
  void anElementThatCutsTerrainLooseIsBlamedForTheComponentItCut() {
    // The pillar at x 4 stands on the ground at y 0, and `cut` takes the stone under it. No cell of
    // the pillar is written, so it is blamed on the element that owns the cell it touches
    var snapshot =
        holding(
            Map.of(
                new Position(4, 0, 4),
                STONE,
                new Position(4, 1, 4),
                STONE,
                new Position(4, 2, 4),
                STONE));
    var cut = element("cut", "minecraft:air", new Position(4, 0, 4), new Position(4, 0, 4));

    CellPlanner.Planned planned = plan(snapshot, cut);

    assertEquals(List.of("AE4090 newly_floating cut"), described(planned));
    assertEquals(cut.place(), planned.findings().getFirst().place());
    assertEquals(List.of(write(new Position(4, 0, 4), STONE, AIR, "cut")), planned.cells());
  }

  @Test
  void aFloatingIslandThatStoodBeforeThePlanIsNotFound() {
    var snapshot = holding(Map.of(new Position(9, 9, 9), STONE));
    var floor = element("floor", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));

    assertEquals(List.of(), plan(snapshot, floor).findings());
  }

  @Test
  void anElementThatRewritesAFloatingIslandThatStoodBeforeThePlanGetsNoFinding() {
    var snapshot = holding(Map.of(new Position(9, 9, 9), STONE, new Position(10, 9, 9), STONE));
    var swap = element("swap", "minecraft:dirt", new Position(9, 9, 9), new Position(9, 9, 9));

    CellPlanner.Planned planned = plan(snapshot, swap);

    // The island floated before, and its cells are the same after.
    assertEquals(List.of(), planned.findings());
    assertEquals(List.of(write(new Position(9, 9, 9), STONE, DIRT, "swap")), planned.cells());
  }

  @Test
  void anElementThatClearsTheEndOfAFloatingIslandThatStoodBeforeThePlanGetsNoFinding() {
    var snapshot =
        holding(
            Map.of(
                new Position(9, 9, 9),
                STONE,
                new Position(10, 9, 9),
                STONE,
                new Position(11, 9, 9),
                STONE));
    var trim = element("trim", "minecraft:air", new Position(11, 9, 9), new Position(11, 9, 9));

    // What is left of the island was whole in the component that floated before.
    assertEquals(List.of(), plan(snapshot, trim).findings());
  }

  @Test
  void eachComponentThatNewlyFloatsGetsItsOwnFindingAtItsElement() {
    var high = element("high", "minecraft:stone", new Position(1, 9, 1), new Position(1, 9, 1));
    var low = element("low", "minecraft:stone", new Position(8, 4, 8), new Position(9, 4, 8));
    var twin = element("twin", "minecraft:stone", new Position(3, 4, 3), new Position(3, 4, 3));

    // Ordered by place, which sorts the files by name.
    assertEquals(
        List.of("AE4091 built_in_air high", "AE4091 built_in_air low", "AE4091 built_in_air twin"),
        described(plan(AIR_ONLY, high, low, twin)));
  }

  @Test
  void anElementThatHoldsNoCellBecauseItIsRefusedDoesNotFloatAnything() {
    // `unlisted` sets a block the registry lacks, so it has no cells and nothing to float.
    var unlisted =
        element("unlisted", "minecraft:glass", new Position(4, 5, 4), new Position(4, 5, 4));

    assertEquals(List.of("AE5001 unlisted_block unlisted"), described(plan(AIR_ONLY, unlisted)));
  }

  @Test
  void aCellNoElementOwnsThatCutsAComponentIsBlamedOnTheElementThatSetsIt() {
    var snapshot = holding(Map.of(new Position(2, 0, 2), STONE, new Position(2, 1, 2), STONE));
    Lowered.Composed pit = composed("pit", Map.of(new Position(2, 0, 2), UNOWNED_AIR));

    CellPlanner.Planned planned = predicted(PlanData.supported(), Map.of(), snapshot, List.of(pit));

    // The cleared cell has no owner, so the element that sets it takes the blame.
    assertEquals(List.of("AE4090 newly_floating pit"), described(planned));
  }

  @Test
  void placingAgainForClaimsKeepsTheCellsThatAreTheDesigns() {
    var top = new Position(2, 1, 2);
    var snapshot = holding(Map.of(new Position(2, 0, 2), STONE, top, STONE));
    Lowered.Composed pit = composed("pit", Map.of(new Position(2, 0, 2), UNOWNED_AIR));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(pit.element()),
            List.of(),
            List.of());

    CellPlanner.Placement placement =
        CellPlanner.place(
            new CellPlanner.SiteInput(site, List.of(pit), Set.of()),
            new CellPlanner.Stored(snapshot, PlanData.supported()),
            FamilyDeclarations.NONE,
            Conditions.NONE);
    CellPlanner.Designed judged =
        placement
            .withBuilt(Set.of(top))
            .withClaims(Set.of(new Position(9, 9, 9)))
            .evaluate(Rules.NONE, Reports.NONE);

    assertEquals(List.of("AE4091 built_in_air pit"), described(judged.planned()));
  }

  @Test
  void aCellThePlanWritesForNoElementIsNotTheDesignsThoughTheIndexRecordedIt() {
    var top = new Position(2, 1, 2);
    var snapshot = holding(Map.of(new Position(2, 0, 2), STONE, top, STONE));
    var unowned =
        new Lowered.SetCell(
            "minecraft:dirt",
            Map.of(),
            Optional.empty(),
            Lowered.Standing.STRUCTURE,
            Optional.empty());
    Lowered.Composed pit =
        composed("pit", Map.of(new Position(2, 0, 2), UNOWNED_AIR, top, unowned));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(pit.element()),
            List.of(),
            List.of());

    CellPlanner.Placement placement =
        CellPlanner.place(
            new CellPlanner.SiteInput(site, List.of(pit), Set.of()),
            new CellPlanner.Stored(snapshot, PlanData.supported()),
            FamilyDeclarations.NONE,
            Conditions.NONE);
    CellPlanner.Designed judged =
        placement.withBuilt(Set.of(top)).evaluate(Rules.NONE, Reports.NONE);

    assertEquals(List.of("AE4090 newly_floating pit"), described(judged.planned()));
  }
}
