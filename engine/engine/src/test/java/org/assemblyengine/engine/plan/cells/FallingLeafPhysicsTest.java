package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.write;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.physics.Physics;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Predicts falling and leaf physics findings and planned block states.
class FallingLeafPhysicsTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  private static final Content SAND = new Content.Plain("minecraft:sand", Map.of());
  private static final Content OAK_LEAVES =
      new Content.Plain(
          "minecraft:oak_leaves",
          Map.of("distance", "7", "persistent", "false", "waterlogged", "false"));

  // The blocks of `PlanData.registry()` with sand, short grass, which is replaceable, and oak
  // leaves, in their vanilla states.
  private static Registry withPhysics() {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    blocks.put("minecraft:sand", RegistryFixtures.family(new Registry.States(Map.of(), Map.of())));
    blocks.put(
        "minecraft:grass",
        RegistryFixtures.family(
            new Registry.States(Map.of(), Map.of()),
            new Registry.Traits(false, List.of(), List.of(), List.of(), true, false)));
    blocks.put(
        "minecraft:oak_leaves",
        RegistryFixtures.family(
            new Registry.States(
                Map.of(
                    "distance", List.of("1", "2", "3", "4", "5", "6", "7"),
                    "persistent", List.of("true", "false"),
                    "waterlogged", List.of("true", "false")),
                OAK_LEAVES.properties())));
    blocks.put(
        "minecraft:oak_log",
        RegistryFixtures.family(
            new Registry.States(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y"))));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The families of sand, which falls, of oak leaves, which a persistent state keeps, and of the
  // oak log.
  private static Map<String, Family> physicsFamilies() {
    return Map.of(
        "minecraft:sand",
        family("minecraft:sand", Map.of(), new Physics(Physics.Role.FALLS, Map.of())),
        "minecraft:oak_leaves",
        family(
            "minecraft:oak_leaves",
            Map.of(),
            new Physics(Physics.Role.LEAF, Map.of("persistent", "true"))),
        "minecraft:oak_log",
        family("minecraft:oak_log", Map.of(), new Physics(Physics.Role.LOG, Map.of())));
  }

  @Test
  void sandOverAPitTheDesignNeverWroteGetsTheFallingFindingAndKeepsItsCells() {
    // The pit at (2, 1, 2) was dug by hand, so the snapshot holds air there and stone around it.
    // The sand touches the stone column at x 3, so it is no floating component.
    var snapshot =
        holding(
            Map.of(
                new Position(2, 0, 2), STONE,
                new Position(3, 0, 2), STONE,
                new Position(3, 1, 2), STONE,
                new Position(3, 2, 2), STONE));
    var cover = element("cover", "minecraft:sand", new Position(2, 2, 2), new Position(2, 2, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(cover), snapshot, withPhysics(), physicsFamilies(), List.of());

    assertEquals(List.of("AE4160 falling cover"), described(planned));
    assertEquals(cover.place(), planned.findings().getFirst().place());
    assertEquals(List.of(write(new Position(2, 2, 2), AIR, SAND, "cover")), planned.cells());
  }

  @Test
  void sandOverShortGrassOrWaterTheSnapshotHoldsGetsTheFallingFinding() {
    // The game lets sand fall into a replaceable block, which
    // the dump says short grass is, and into water, which the dump here does not list. The stone
    // column at x 3 keeps the sand from floating.
    var over =
        Map.of(
            "minecraft:grass",
            PlanData.grass(),
            "minecraft:water",
            new Content.Plain("minecraft:water", Map.of("level", "0")));

    for (Map.Entry<String, Content> free : over.entrySet()) {
      var snapshot =
          holding(
              Map.of(
                  new Position(2, 0, 2), STONE,
                  new Position(2, 1, 2), free.getValue(),
                  new Position(3, 0, 2), STONE,
                  new Position(3, 1, 2), STONE,
                  new Position(3, 2, 2), STONE));
      var cover = element("cover", "minecraft:sand", new Position(2, 2, 2), new Position(2, 2, 2));

      CellPlanner.Planned planned =
          plan(PlanData.site(cover), snapshot, withPhysics(), physicsFamilies(), List.of());

      assertEquals(List.of("AE4160 falling cover"), described(planned), free.getKey());
      assertEquals(
          List.of(write(new Position(2, 2, 2), AIR, SAND, "cover")),
          planned.cells(),
          free.getKey());
    }
  }

  @Test
  void sandOverStoneTheSnapshotHoldsGetsNoFinding() {
    // Stone is a listed block without the replaceable trait.
    var snapshot =
        holding(
            Map.of(
                new Position(2, 0, 2), STONE,
                new Position(2, 1, 2), STONE));
    var cover = element("cover", "minecraft:sand", new Position(2, 2, 2), new Position(2, 2, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(cover), snapshot, withPhysics(), physicsFamilies(), List.of());

    assertEquals(List.of(), described(planned));
  }

  @Test
  void aLeafWithNoLogNearGetsTheDecayingFindingAndKeepsItsCells() {
    var snapshot = holding(Map.of(new Position(8, 0, 2), STONE));
    var canopy =
        element("canopy", "minecraft:oak_leaves", new Position(8, 1, 2), new Position(8, 1, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(canopy), snapshot, withPhysics(), physicsFamilies(), List.of());

    // A `cells` element sets the default state, which is not
    // kept.
    assertEquals(List.of("AE4161 decaying canopy"), described(planned));
    assertEquals(List.of(write(new Position(8, 1, 2), AIR, OAK_LEAVES, "canopy")), planned.cells());
  }

  @Test
  void aLogClearedUnderLeavesThePlanDoesNotWriteGetsTheDecayingFindingAtTheClear() {
    // The leaf at (8, 2, 2) stands on the log at (8, 1, 2) and beside a stone column, so it holds
    // before the plan and floats in no component after it.
    var leaf = OAK_LEAVES;
    var log = new Content.Plain("minecraft:oak_log", Map.of("axis", "y"));
    var snapshot =
        holding(
            Map.of(
                new Position(8, 0, 2), STONE,
                new Position(8, 1, 2), log,
                new Position(8, 2, 2), leaf,
                new Position(9, 0, 2), STONE,
                new Position(9, 1, 2), STONE,
                new Position(9, 2, 2), STONE));
    var cut = element("cut", "minecraft:air", new Position(8, 1, 2), new Position(8, 1, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(cut), snapshot, withPhysics(), physicsFamilies(), List.of());

    // The plan writes no leaf, and the leaf decays after the
    // plan but not before it, so the element that cut the log is blamed.
    assertEquals(List.of("AE4161 decaying cut"), described(planned));
    assertEquals(List.of(write(new Position(8, 1, 2), log, AIR, "cut")), planned.cells());
  }

  @Test
  void anUnownedClearThatRemovesALogAttributesDecayToItsWriter() {
    var at = new Position(8, 1, 2);
    var snapshot =
        holding(
            Map.of(
                new Position(8, 0, 2),
                STONE,
                at,
                OAK_LOG,
                new Position(8, 2, 2),
                OAK_LEAVES,
                new Position(9, 0, 2),
                STONE,
                new Position(9, 1, 2),
                STONE,
                new Position(9, 2, 2),
                STONE));
    var clear =
        new Lowered.SetCell(
            "minecraft:air",
            Map.of(),
            Optional.empty(),
            Lowered.Standing.STRUCTURE,
            Optional.empty());
    var cut = composed("cut", Map.of(at, clear));

    CellPlanner.Planned planned = planLeaves(snapshot, List.of(cut));

    assertEquals(List.of("AE4161 decaying cut"), described(planned));
    assertEquals(cut.element().place(), planned.findings().getFirst().place());
    assertEquals(
        List.of(new WriteCell(at, OAK_LOG, AIR, Optional.empty(), List.of())), planned.cells());
  }

  private static final Content OAK_LOG =
      new Content.Plain("minecraft:oak_log", Map.of("axis", "y"));

  // Oak leaves that are not kept, at the distance.
  private static Content leaf(int distance) {
    return new Content.Plain(
        "minecraft:oak_leaves",
        Map.of(
            "distance", Integer.toString(distance), "persistent", "false", "waterlogged", "false"));
  }

  // The plan of the elements and extension elements, with the physics families.
  private static CellPlanner.Planned planLeaves(
      StoredSnapshot snapshot, List<Lowered> lowered, Site.Element... elements) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(elements),
            lowered.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return plan(site, snapshot, withPhysics(), physicsFamilies(), lowered);
  }

  @Test
  void aLeafBesideALogIsWrittenAtDistanceOne() {
    var floor =
        Map.<Position, Content>of(new Position(8, 0, 2), STONE, new Position(9, 0, 2), STONE);
    var trunk = element("trunk", "minecraft:oak_log", new Position(8, 1, 2), new Position(8, 1, 2));
    var canopy =
        element("canopy", "minecraft:oak_leaves", new Position(9, 1, 2), new Position(9, 1, 2));

    CellPlanner.Planned planned = planLeaves(holding(floor), List.of(), trunk, canopy);

    // A cells element sets the default state, which holds 7, and the plan writes the
    // distance the leaf rule counts. The leaf does not decay, so there is no finding.
    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            write(new Position(8, 1, 2), AIR, OAK_LOG, "trunk"),
            write(new Position(9, 1, 2), AIR, leaf(1), "canopy")),
        planned.cells());
  }

  @Test
  void predictingLeafDistancePreservesThePayloadAndOtherProperties() {
    var payload = "e30=";
    var families = new LinkedHashMap<>(physicsFamilies());
    Family original = families.get("minecraft:oak_leaves");
    families.put(
        "minecraft:oak_leaves",
        family(
            "minecraft:oak_leaves",
            new Family.Writes(
                Optional.of(payload), original.mask(), original.merge(), original.designSet()),
            original.behavior()));

    var blocks = new LinkedHashMap<>(withPhysics().blocks());
    Registry.Family leafBlock = blocks.get("minecraft:oak_leaves");
    blocks.put(
        "minecraft:oak_leaves",
        RegistryFixtures.family(leafBlock.states(), RegistryFixtures.blockEntity()));

    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var snapshot = holding(Map.of(new Position(8, 1, 2), OAK_LOG, new Position(9, 0, 2), STONE));
    var canopy =
        element("canopy", "minecraft:oak_leaves", new Position(9, 1, 2), new Position(9, 1, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(canopy), snapshot, registry, families, List.of());

    assertEquals(
        new Content.WithPayload("minecraft:oak_leaves", leaf(1).properties(), payload),
        planned.cells().getFirst().to());
  }

  @Test
  void eachLeafOfARowIsWrittenAtItsOwnDistanceAlongTheLeavesThePlanSets() {
    var floor = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);

    for (int x = 8; x <= 14; x++) {
      floor.put(new Position(x, 0, 2), STONE);
    }

    var trunk = element("trunk", "minecraft:oak_log", new Position(8, 1, 2), new Position(8, 1, 2));
    var branch =
        element("branch", "minecraft:oak_leaves", new Position(9, 1, 2), new Position(14, 1, 2));

    CellPlanner.Planned planned = planLeaves(holding(floor), List.of(), trunk, branch);

    // The leaf at x is x - 8 steps from the log, along the leaves the same element
    // sets, which the plan counts in one pass.
    var expected = new ArrayList<WriteCell>();
    expected.add(write(new Position(8, 1, 2), AIR, OAK_LOG, "trunk"));

    for (int x = 9; x <= 14; x++) {
      expected.add(write(new Position(x, 1, 2), AIR, leaf(x - 8), "branch"));
    }

    assertEquals(List.of(), described(planned));
    assertEquals(expected, planned.cells());
  }

  @Test
  void aLogTheSnapshotHoldsCountsAndALeafAlreadyAtItsDistanceIsInPlace() {
    var snapshot =
        holding(
            Map.of(
                new Position(8, 0, 2), STONE,
                new Position(9, 0, 2), STONE,
                new Position(10, 0, 2), STONE,
                new Position(8, 1, 2), OAK_LOG,
                new Position(9, 1, 2), leaf(1)));
    var near =
        element("near", "minecraft:oak_leaves", new Position(9, 1, 2), new Position(9, 1, 2));
    var far =
        element("far", "minecraft:oak_leaves", new Position(10, 1, 2), new Position(10, 1, 2));

    CellPlanner.Planned planned = planLeaves(snapshot, List.of(), near, far);

    // The leaf at (9, 1, 2) holds distance 1 beside the log, which is its
    // planned content, so only the leaf the snapshot lacks is written, at distance 2. The element
    // that sets only a leaf in place writes nothing.
    assertEquals(List.of("AE5007 nothing_written near"), described(planned));
    assertEquals(List.of(write(new Position(10, 1, 2), AIR, leaf(2), "far")), planned.cells());
  }

  @Test
  void aKeptLeafKeepsTheDistanceTheDesignSetsAndAnotherLeafLosesIt() {
    var snapshot =
        holding(
            Map.of(
                new Position(8, 0, 2), STONE,
                new Position(9, 0, 2), STONE,
                new Position(10, 0, 2), STONE,
                new Position(9, 1, 2), OAK_LOG));
    var kept = owned("ext", "minecraft:oak_leaves", Map.of("persistent", "true"));
    var set = owned("ext", "minecraft:oak_leaves", Map.of("distance", "4"));
    var extension =
        composed("ext", Map.of(new Position(8, 1, 2), kept, new Position(10, 1, 2), set));

    CellPlanner.Planned planned = planLeaves(snapshot, List.of(extension));

    // The persistent leaf never decays, so it keeps its distance 7 though it stands
    // beside a log, and the other is written at the distance the rule counts, not the 4 it sets.
    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(
            write(
                new Position(8, 1, 2),
                AIR,
                new Content.Plain(
                    "minecraft:oak_leaves",
                    Map.of("distance", "7", "persistent", "true", "waterlogged", "false")),
                "ext",
                "body"),
            write(new Position(10, 1, 2), AIR, leaf(1), "ext", "body")),
        planned.cells());
  }

  @Test
  void aLeafWhoseBlockTheRegistryGivesNoDistanceKeepsItsContent() {
    var blocks = new LinkedHashMap<>(withPhysics().blocks());
    blocks.put(
        "minecraft:oak_leaves",
        RegistryFixtures.family(
            new Registry.States(
                Map.of("persistent", List.of("true", "false")), Map.of("persistent", "false"))));

    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var snapshot = holding(Map.of(new Position(8, 0, 2), STONE, new Position(9, 0, 2), STONE));
    var trunk = element("trunk", "minecraft:oak_log", new Position(8, 1, 2), new Position(8, 1, 2));
    var canopy =
        element("canopy", "minecraft:oak_leaves", new Position(9, 1, 2), new Position(9, 1, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(trunk, canopy), snapshot, registry, physicsFamilies(), List.of());

    // With no `distance` among the block's properties there is none to write.
    assertEquals(
        write(
            new Position(9, 1, 2),
            AIR,
            new Content.Plain("minecraft:oak_leaves", Map.of("persistent", "false")),
            "canopy"),
        planned.cells().get(1));
  }

  @Test
  void aBlockWithNoPhysicsNeitherFallsNorDecays() {
    // Sand in the air and a leaf with no log, of blocks with no family: the rules find no role.
    // Both float in the chunk of air, which only the floating rule finds.
    var cover = element("cover", "minecraft:sand", new Position(2, 2, 2), new Position(2, 2, 2));
    var canopy =
        element("canopy", "minecraft:oak_leaves", new Position(8, 2, 2), new Position(8, 2, 2));

    assertEquals(
        List.of("AE4091 built_in_air canopy", "AE4091 built_in_air cover"),
        described(
            plan(PlanData.site(cover, canopy), AIR_ONLY, withPhysics(), Map.of(), List.of())));
  }

  @Test
  void sandBuiltInTheAirStillFallsThoughTheFloatingItMakesOnlyWarns() {
    var cover = element("cover", "minecraft:sand", new Position(2, 2, 2), new Position(2, 2, 2));

    CellPlanner.Planned planned =
        plan(PlanData.site(cover), AIR_ONLY, withPhysics(), physicsFamilies(), List.of());

    assertEquals(List.of("AE4091 built_in_air cover", "AE4160 falling cover"), described(planned));
    assertEquals(
        List.of(true, false),
        planned.findings().stream().map(finding -> finding.code().warning()).toList());
  }
}
