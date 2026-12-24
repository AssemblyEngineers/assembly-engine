package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.FENCE;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.SLAB;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.side;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.slab;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what a block with arms above a wall does to it, and which blocks of unset cells a write can
/// change.
class ArmedCapCellPlannerTest {
  private static final String WALL = "minecraft:cobblestone_wall";
  private static final String STAIR = "minecraft:oak_stairs";
  // A block whose family raises a post and has rules for the north and south sides alone.
  private static final String RAIL = "fixture:rail";
  // A block whose family raises a post and has no rules.
  private static final String TORCH = "fixture:torch";
  // A block with rules for all four sides whose family neither has nor raises a post.
  private static final String PIPE = "fixture:pipe";
  // A block with a `shape` that no family describes.
  private static final String TRACK = "fixture:track";

  private static final Position AT = new Position(5, 1, 5);
  private static final Position ABOVE = new Position(5, 2, 5);
  private static final Position EAST = new Position(6, 1, 5);
  private static final Position WEST = new Position(4, 1, 5);

  private static final List<Registry.Direction> SIDES =
      List.of(
          Registry.Direction.NORTH,
          Registry.Direction.SOUTH,
          Registry.Direction.WEST,
          Registry.Direction.EAST);

  private static Registry.States sided(List<String> values, String unconnected) {
    var properties = new LinkedHashMap<String, List<String>>();
    var defaults = new LinkedHashMap<String, String>();
    for (Registry.Direction side : SIDES) {
      properties.put(side(side), values);
      defaults.put(side(side), unconnected);
    }
    if (values.size() > 2) {
      properties.put("up", List.of("true", "false"));
      defaults.put("up", "true");
    }
    return new Registry.States(properties, defaults);
  }

  private static Registry.FaceRule faces(Map<String, String> when, Registry.Direction... faces) {
    return new Registry.FaceRule(List.of(faces), when);
  }

  private static Registry.Family sturdyWhen(Registry.States states, Registry.FaceRule... rules) {
    return RegistryFixtures.family(
        states, new Registry.Traits(false, List.of(), List.of(), List.of(rules), false, false));
  }

  private static Registry registry() {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    blocks.put(WALL, RegistryFixtures.family(sided(List.of("none", "low", "tall"), "none")));
    blocks.put(FENCE, RegistryFixtures.family(sided(List.of("true", "false"), "false")));
    blocks.put(RAIL, RegistryFixtures.family(sided(List.of("true", "false"), "false")));
    blocks.put(PIPE, RegistryFixtures.family(sided(List.of("true", "false"), "false")));
    blocks.put(TORCH, RegistryFixtures.family(new Registry.States(Map.of(), Map.of())));
    blocks.put(
        TRACK,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("shape", List.of("straight", "curved")), Map.of("shape", "straight"))));
    var stair =
        new Registry.States(
            Map.of(
                "facing", List.of("north", "south", "west", "east"),
                "half", List.of("bottom", "top"),
                "shape",
                    List.of("straight", "inner_left", "inner_right", "outer_left", "outer_right")),
            Map.of("facing", "north", "half", "bottom", "shape", "straight"));
    blocks.put(
        STAIR,
        sturdyWhen(
            stair,
            faces(Map.of("facing", "north", "shape", "straight"), Registry.Direction.NORTH),
            faces(
                Map.of("facing", "north", "shape", "inner_left"),
                Registry.Direction.NORTH,
                Registry.Direction.WEST),
            faces(Map.of("facing", "east", "shape", "straight"), Registry.Direction.WEST)));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static SortedMap<String, Connection> rules(
      List<Registry.Direction> sides, String connected, String unconnected, String neighbor) {
    var rules = new TreeMap<String, Connection>();
    for (Registry.Direction side : sides) {
      rules.put(
          side(side),
          new Connection(
              side,
              connected,
              unconnected,
              List.of(any(neighbor), new Connection.Neighbor.Sturdy(CellPrediction.opposite(side))),
              neighbor.equals(WALL) ? Optional.of("tall") : Optional.empty()));
    }
    return rules;
  }

  private static Family block(String block, Family.Behavior behavior) {
    var mask = new Mask(List.copyOf(behavior.connections().keySet()), List.of(), List.of());
    return family(block, new Family.Writes(Optional.empty(), mask, List.of(), List.of()), behavior);
  }

  private static Map<String, Family> families() {
    var none = new TreeMap<String, Connection>();
    Corner corner =
        new Corner(
            "shape",
            "facing",
            "half",
            "straight",
            "inner_left",
            "inner_right",
            "outer_left",
            "outer_right");
    return Map.of(
        WALL,
            block(
                WALL,
                new Family.Behavior(
                    rules(SIDES, "low", "none", WALL),
                    Optional.empty(),
                    Optional.of(new Post("up", "true", "false")),
                    false)),
        FENCE,
            block(
                FENCE,
                new Family.Behavior(
                    rules(SIDES, "true", "false", FENCE),
                    Optional.empty(),
                    Optional.empty(),
                    true)),
        RAIL,
            block(
                RAIL,
                new Family.Behavior(
                    rules(SIDES.subList(0, 2), "true", "false", RAIL),
                    Optional.empty(),
                    Optional.empty(),
                    true)),
        STAIR,
            block(
                STAIR,
                new Family.Behavior(
                    none, Optional.empty(), Optional.empty(), false, Optional.of(corner))),
        TORCH, block(TORCH, new Family.Behavior(none, Optional.empty(), Optional.empty(), true)),
        PIPE,
            block(
                PIPE,
                new Family.Behavior(
                    rules(SIDES, "true", "false", PIPE),
                    Optional.empty(),
                    Optional.empty(),
                    false)));
  }

  // A content of a sided block with the sides named by their letters connected.
  private static Content arms(String block, String connected) {
    var properties = new TreeMap<String, String>();
    for (Registry.Direction side : SIDES) {
      properties.put(side(side), Boolean.toString(connected.contains(side(side).substring(0, 1))));
    }
    return new Content.Plain(block, properties);
  }

  private static Content stair(String facing, String shape) {
    return new Content.Plain(STAIR, Map.of("facing", facing, "half", "bottom", "shape", shape));
  }

  private static CellPlanner.Planned planned(StoredSnapshot snapshot, Site.Element... elements) {
    return predicted(registry(), families(), snapshot, List.of(), elements);
  }

  private static List<String> untold(CellPlanner.Planned planned) {
    return described(planned).stream().filter(found -> found.startsWith("AE5270 ")).toList();
  }

  private static Map<String, String> to(CellPlanner.Planned planned, Position at) {
    var to = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    for (var cell : planned.cells()) {
      to.put(cell.at(), cell.to());
    }
    return to.get(at).properties();
  }

  // A wall lined from west to east by the stone on each side of it.
  private static Map<Position, Content> lined() {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(WEST, STONE);
    held.put(EAST, STONE);
    return held;
  }

  private static Site.Element wall() {
    return element("wall", WALL, AT, AT);
  }

  @Test
  void aFamilyWithRulesForSomeSidesHasArmsAtThoseOnly() {
    var held = lined();
    // The snapshot's rail says it connects on every side, but its family reads north and south, so
    // it has no arm over the line.
    held.put(ABOVE, arms(RAIL, "nswe"));

    CellPlanner.Planned across = planned(holding(held), wall());

    assertEquals("true", to(across, AT).get("up"));
    assertEquals("low", to(across, AT).get("west"));

    var turned = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    turned.put(new Position(5, 1, 4), STONE);
    turned.put(new Position(5, 1, 6), STONE);
    turned.put(ABOVE, arms(RAIL, "ns"));

    CellPlanner.Planned along = planned(holding(turned), wall());

    assertEquals("false", to(along, AT).get("up"));
    assertEquals("tall", to(along, AT).get("north"));
  }

  @Test
  void aWriteBesideAnUnsetBlockWithArmsAboveALinedWallUnsettlesIt() {
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));
    var beside = element("beside", "minecraft:stone", new Position(5, 2, 4), new Position(5, 2, 4));

    assertEquals(List.of(), untold(planned(holding(held), wall())));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), beside)));

    // An end is raised whatever stands on it.
    held.remove(EAST);
    assertEquals(List.of(), untold(planned(holding(held), wall(), beside)));
  }

  @Test
  void aSlabIsSettledAndABlockWhoseTypeHasOtherValuesIsNot() {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(EAST, slab("bottom"));

    assertEquals(List.of(), untold(planned(holding(held), wall())));

    // The same faces under values that are not a slab's.
    var blocks = new LinkedHashMap<>(registry().blocks());
    blocks.put(
        SLAB,
        sturdyWhen(
            new Registry.States(Map.of("type", List.of("bottom", "top")), Map.of("type", "bottom")),
            faces(Map.of("type", "bottom"), Registry.Direction.DOWN)));
    var other = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(predicted(other, families(), holding(held), List.of(), wall())));
  }

  @Test
  void aSlabWhoseFacesFollowAnotherPropertyIsNotSettled() {
    var blocks = new LinkedHashMap<>(registry().blocks());
    blocks.put(
        SLAB,
        sturdyWhen(
            new Registry.States(
                Map.of("type", List.of("top", "bottom", "double"), "lit", List.of("true", "false")),
                Map.of("type", "bottom", "lit", "false")),
            faces(Map.of("type", "bottom", "lit", "false"), Registry.Direction.DOWN)));
    var other = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var held = holding(Map.of(EAST, slab("bottom")));

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(predicted(other, families(), held, List.of(), wall())));
  }

  @Test
  void aStairIsSettledWhileTheCornerRuleGivesTheShapeItHolds() {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(WEST, STONE);
    held.put(EAST, stair("north", "inner_left"));
    // The stair behind turns it, so it holds the shape the rule gives.
    held.put(new Position(6, 1, 6), stair("west", "straight"));

    CellPlanner.Planned settled = planned(holding(held), wall());

    assertEquals(List.of(), untold(settled));
    assertEquals("low", to(settled, AT).get("east"));
    assertEquals("false", to(settled, AT).get("up"));

    var gap = element("gap", "minecraft:air", new Position(6, 1, 6), new Position(6, 1, 6));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), gap)));
  }

  @Test
  void aStairWhoseRuleReadsAnUnknownCellIsNotSettled() {
    var edge = element("wall", WALL, new Position(14, 1, 5), new Position(14, 1, 5));
    var held = holding(Map.of(new Position(15, 1, 5), stair("east", "straight")));

    assertEquals(List.of("AE5270 unsettled_neighbor wall"), untold(planned(held, edge)));
  }

  @Test
  void aStairWithNoCornerDeclaredIsNotSettled() {
    var families = new LinkedHashMap<>(families());
    families.remove(STAIR);
    var held = holding(Map.of(EAST, stair("north", "straight")));

    assertEquals(List.of(), untold(planned(held, wall())));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(predicted(registry(), families, held, List.of(), wall())));
  }

  @Test
  void aWriteReachesTheBlockAboveThroughAStairItTurnsAndNotThroughASettledOne() {
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));
    var far = element("far", "minecraft:stone", new Position(7, 2, 5), new Position(7, 2, 5));

    held.put(new Position(6, 2, 5), stair("north", "straight"));
    assertEquals(List.of(), untold(planned(holding(held), wall(), far)));

    // No stair turns this one, so the rule gives it another shape than it holds.
    held.put(new Position(6, 2, 5), stair("north", "inner_left"));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), far)));
  }

  @Test
  void aBlockThatRaisesAPostAndHasNoArmsIsNotChangedByAWriteBesideIt() {
    var held = lined();
    held.put(ABOVE, new Content.Plain(TORCH, Map.of()));
    var beside = element("beside", "minecraft:stone", new Position(5, 2, 4), new Position(5, 2, 4));

    assertEquals(List.of(), untold(planned(holding(held), wall(), beside)));
  }

  @Test
  void theArmsOfABlockThatNeitherHasNorRaisesAPostDoNotCoverASide() {
    var held = lined();
    held.put(ABOVE, arms(PIPE, "nswe"));

    assertEquals("low", to(planned(holding(held), wall()), AT).get("west"));
  }

  @Test
  void aStairWhoseFacesAlsoFollowAPropertyItsCornerDoesNotNameIsNotSettled() {
    var blocks = new LinkedHashMap<>(registry().blocks());
    var lit =
        new Registry.States(
            Map.of(
                "facing", List.of("north", "south", "west", "east"),
                "half", List.of("bottom", "top"),
                "shape",
                    List.of("straight", "inner_left", "inner_right", "outer_left", "outer_right"),
                "lit", List.of("true", "false")),
            Map.of("facing", "north", "half", "bottom", "shape", "straight", "lit", "false"));
    blocks.put(
        STAIR,
        sturdyWhen(
            lit,
            faces(
                Map.of("facing", "north", "shape", "straight", "lit", "false"),
                Registry.Direction.NORTH)));
    var other = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var content =
        new Content.Plain(
            STAIR,
            Map.of("facing", "north", "half", "bottom", "shape", "straight", "lit", "false"));
    var held = holding(Map.of(EAST, content));

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(predicted(other, families(), held, List.of(), wall())));
  }

  @Test
  void aStairBesideABlockWithAShapeNoFamilyDescribesIsNotSettled() {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(EAST, stair("north", "straight"));
    held.put(new Position(6, 1, 4), STONE);

    assertEquals(List.of(), untold(planned(holding(held), wall())));

    // The game may turn the stair for a block like this one, as it does for another stair.
    held.put(new Position(6, 1, 4), new Content.Plain(TRACK, Map.of("shape", "straight")));
    assertEquals(List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall())));
  }

  @Test
  void aSetBlockWithArmsAndNoPostIsAsUnsettledAsTheCellsAtItsSides() {
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var held = lined();
    held.put(new Position(6, 2, 5), stair("north", "straight"));

    assertEquals(List.of(), untold(planned(holding(held), wall(), cap)));

    held.put(new Position(6, 2, 5), stair("north", "inner_left"));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), cap)));

    // An end is raised whatever stands on it.
    held.remove(EAST);
    assertEquals(List.of(), untold(planned(holding(held), wall(), cap)));

    // A wall set above has a post, so the finding is its own and the wall below gets none.
    held.put(EAST, STONE);
    var capping = element("cap", WALL, ABOVE, ABOVE);
    assertEquals(
        List.of("AE5270 unsettled_neighbor cap"), untold(planned(holding(held), wall(), capping)));
  }

  @Test
  void wallsRewrittenUnderALineOfFencesAreNotUnsettledByEachOther() {
    var walls = element("walls", WALL, AT, EAST);
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(WEST, STONE);
    held.put(new Position(7, 1, 5), STONE);
    held.put(ABOVE, arms(FENCE, "we"));
    held.put(new Position(6, 2, 5), arms(FENCE, "we"));

    assertEquals(List.of(), untold(planned(holding(held), walls)));

    // The fence beside the one above changes its own arm for this write, and no other.
    held.put(EAST, STONE);
    var side = element("side", "minecraft:stone", new Position(6, 2, 4), new Position(6, 2, 4));
    assertEquals(List.of(), untold(planned(holding(held), wall(), side)));
  }

  @Test
  void aWriteAboveABlockWithArmsChangesItOnlyWhenItHasAPost() {
    var above = element("above", "minecraft:stone", new Position(5, 3, 5), new Position(5, 3, 5));
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));

    assertEquals(List.of(), untold(planned(holding(held), wall(), above)));

    held.put(ABOVE, capping(true, ""));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), above)));
  }

  @Test
  void aWriteReachesAWallThroughTheWallAboveItAndTheBlockWithArmsOverThat() {
    var held = lined();
    held.put(ABOVE, capping(true, ""));
    held.put(new Position(5, 3, 5), arms(FENCE, ""));
    var beside = element("beside", "minecraft:stone", new Position(5, 3, 4), new Position(5, 3, 4));

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), wall(), beside)));
  }

  @Test
  void aBlockWithArmsThatIsInPlaceKeepsTheArmsAtSidesThatAreNotWritten() {
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var held = lined();
    // Arms on every side with nothing beside them, as a block placed without an update holds them.
    held.put(ABOVE, arms(FENCE, "nswe"));

    CellPlanner.Planned armed = planned(holding(held), wall(), cap);

    assertEquals("tall", to(armed, AT).get("west"));
    assertEquals("false", to(armed, AT).get("up"));

    // No arm between two stones.
    held.put(ABOVE, arms(FENCE, ""));
    held.put(new Position(4, 2, 5), STONE);
    held.put(new Position(6, 2, 5), STONE);

    CellPlanner.Planned bare = planned(holding(held), wall(), cap);

    assertEquals("low", to(bare, AT).get("west"));
    assertEquals("true", to(bare, AT).get("up"));
  }

  @Test
  void aWriteAtASideOfABlockWithArmsThatIsInPlaceReworksThatArmOnly() {
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var west = element("west", "minecraft:stone", new Position(4, 2, 5), new Position(4, 2, 5));
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));
    held.put(new Position(6, 2, 5), STONE);

    CellPlanner.Planned planned = planned(holding(held), wall(), cap, west);

    assertEquals("tall", to(planned, AT).get("west"));
    assertEquals("low", to(planned, AT).get("east"));
  }

  @Test
  void anArmBesideAStairThatIsNotWrittenFollowsTheStairWhenAWriteTurnsIt() {
    var families = maskedStairs();
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var turned = element("turned", STAIR, new Position(6, 2, 5), new Position(6, 2, 5));
    var beside = element("beside", "minecraft:stone", new Position(7, 2, 5), new Position(7, 2, 5));
    var held = lined();
    // The fence holds the arm the stair's west face gives it in the shape the stair holds.
    held.put(ABOVE, arms(FENCE, "e"));
    held.put(new Position(6, 2, 5), stair("north", "inner_left"));

    CellPlanner.Planned still =
        predicted(registry(), families, holding(held), List.of(), wall(), cap, turned);
    CellPlanner.Planned reshaped =
        predicted(registry(), families, holding(held), List.of(), wall(), cap, turned, beside);

    assertEquals("tall", to(still, AT).get("east"));
    assertEquals("low", to(reshaped, AT).get("east"));
  }

  @Test
  void anArmBesideABlockWithArmsIsReworkedWhenAWriteChangesThatBlock() {
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var beside = element("beside", "minecraft:stone", new Position(4, 2, 4), new Position(4, 2, 4));
    var held = lined();
    // No arm toward the fence beside it, as a block placed without an update holds it.
    held.put(ABOVE, arms(FENCE, ""));
    held.put(new Position(4, 2, 5), arms(FENCE, ""));

    assertEquals("low", to(planned(holding(held), wall(), cap), AT).get("west"));
    assertEquals("tall", to(planned(holding(held), wall(), cap, beside), AT).get("west"));
  }

  @Test
  void aChainRunsThroughASetStairThatIsInPlaceAndThatAWriteTurns() {
    var families = maskedStairs();
    var kept = element("kept", STAIR, new Position(6, 2, 5), new Position(6, 2, 5));
    var turned = element("turned", "minecraft:stone", new Position(6, 2, 6), new Position(6, 2, 6));
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));
    held.put(new Position(6, 2, 5), stair("north", "inner_left"));
    held.put(new Position(6, 2, 6), stair("west", "straight"));

    assertEquals(
        List.of(), untold(predicted(registry(), families, holding(held), List.of(), wall(), kept)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(predicted(registry(), families, holding(held), List.of(), wall(), kept, turned)));
  }

  @Test
  void aChainRunsThroughASetBlockWithArmsThatIsInPlace() {
    var cap = element("cap", FENCE, new Position(5, 3, 5), new Position(5, 3, 5));
    var beside = element("beside", "minecraft:stone", new Position(4, 3, 5), new Position(4, 3, 5));
    var held = lined();
    held.put(ABOVE, capping(true, ""));
    held.put(new Position(5, 3, 5), arms(FENCE, ""));

    assertEquals(List.of(), untold(planned(holding(held), wall(), cap)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), cap, beside)));
  }

  @Test
  void aWallSetAboveThatIsInPlaceIsJudgedForTheBlockWithArmsOverIt() {
    var upper = element("upper", WALL, ABOVE, ABOVE);
    var beside = element("beside", "minecraft:stone", new Position(5, 3, 4), new Position(5, 3, 4));
    var held = lined();
    held.put(new Position(4, 2, 5), STONE);
    held.put(new Position(6, 2, 5), STONE);
    held.put(ABOVE, capping(false, "we"));
    held.put(new Position(5, 3, 5), capping(false, "we"));

    assertEquals(List.of(), untold(planned(holding(held), wall(), upper)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, beside)));
  }

  @Test
  void aWallSetAboveThatIsInPlaceIsJudgedForTheStairBesideItThatAWriteTurns() {
    var upper = element("upper", WALL, ABOVE, ABOVE);
    var gap = element("gap", "minecraft:air", new Position(6, 2, 6), new Position(6, 2, 6));
    var held = lined();
    held.put(new Position(4, 2, 5), STONE);
    held.put(ABOVE, capping(false, "we"));
    held.put(new Position(6, 2, 5), stair("north", "inner_left"));
    held.put(new Position(6, 2, 6), stair("west", "straight"));

    assertEquals(List.of(), untold(planned(holding(held), wall(), upper)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, gap)));
  }

  @Test
  void besideABlockInPlaceAnUnsettledStairCountsOnlyWhenAWriteReachesIt() {
    var cap = element("cap", FENCE, ABOVE, ABOVE);
    var far = element("far", "minecraft:stone", new Position(7, 2, 5), new Position(7, 2, 5));
    var held = lined();
    held.put(ABOVE, arms(FENCE, ""));
    // No stair turns this one, so the rule gives it another shape than it holds.
    held.put(new Position(6, 2, 5), stair("north", "inner_left"));

    assertEquals(List.of(), untold(planned(holding(held), wall(), cap)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), cap, far)));
  }

  @Test
  void aWallWithAnUnreadSideIsUnsettledUnderARaisedWallThatAWriteCanChange() {
    var edge = new Position(15, 1, 5);
    var under = element("wall", WALL, edge, edge);
    var beside =
        element("beside", "minecraft:stone", new Position(15, 2, 4), new Position(15, 2, 4));
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(15, 2, 5), capping(true, "nwe"));

    // With no write near it the wall above stays raised, which tells the post under it.
    assertEquals(List.of(), untold(planned(holding(held), under)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, beside)));

    // With air to the west no line is left, whatever the unread side does.
    held.remove(new Position(14, 1, 5));
    assertEquals(List.of(), untold(planned(holding(held), under, beside)));

    // No write gives the wall above an arm over the edge, so it never lowers a line through it.
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(15, 2, 5), capping(true, "nw"));
    assertEquals(List.of(), untold(planned(holding(held), under, beside)));

    // An arm missing at a side that is read can come with a write there.
    held.put(new Position(15, 2, 5), capping(true, "ne"));
    assertEquals(List.of(), untold(planned(holding(held), under, beside)));
    var west = element("west", "minecraft:stone", new Position(14, 2, 5), new Position(14, 2, 5));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, west)));
  }

  @Test
  void anUnreadSideLeavesALineAlongTheOtherTwoSides() {
    var edge = new Position(15, 1, 5);
    var under = element("wall", WALL, edge, edge);
    var beside =
        element("beside", "minecraft:stone", new Position(14, 2, 5), new Position(14, 2, 5));
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(15, 1, 4), STONE);
    held.put(new Position(15, 1, 6), STONE);
    held.put(new Position(15, 2, 5), capping(true, "nse"));

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, beside)));

    // One of the two alone is a line with no choice for the unread side.
    held.remove(new Position(15, 1, 6));
    assertEquals(List.of(), untold(planned(holding(held), under, beside)));

    // A side in no line raises the wall whatever is above it, though the other two sides may form
    // one.
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(15, 2, 5), capping(true, "we"));
    assertEquals(List.of(), untold(planned(holding(held), under, beside)));
    held.remove(new Position(15, 1, 4));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, beside)));
  }

  @Test
  void aWallInPlaceAboveWhosePostCannotBeToldAgainUnsettlesTheWallUnderIt() {
    var held = linedUnder("we");
    var upper = lowered("upper", ABOVE);
    var lamp = element("lamp", "minecraft:lantern", new Position(5, 3, 5), new Position(5, 3, 5));
    var torch = element("torch", TORCH, new Position(5, 2, 4), new Position(5, 2, 4));
    var north = element("north", "minecraft:stone", new Position(5, 2, 4), new Position(5, 2, 4));
    var south = element("south", "minecraft:stone", new Position(5, 2, 6), new Position(5, 2, 6));

    // Nothing that the post of the wall in place follows changes, so it keeps the one it holds.
    assertEquals(List.of(), untold(planned(holding(held), wall(), upper, torch)));
    // Under a lantern the plan cannot tell what the game makes of it.
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, lamp)));

    held.put(new Position(5, 3, 5), PlanData.lantern(false));
    assertEquals(List.of(), untold(planned(holding(held), wall(), upper, torch)));
    // Two more arms leave the sides in a line, so the lantern still decides.
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, north, south)));
    // A third arm alone raises it whatever is above, so it is written raised.
    assertEquals(List.of(), untold(planned(holding(held), wall(), upper, north)));
  }

  @Test
  void aWallInPlaceWhoseArmsCoverNoLineBelowRaisesThePostUnderItEitherWay() {
    var held = linedUnder("");
    held.put(new Position(5, 2, 4), STONE);
    held.put(new Position(5, 2, 6), STONE);
    held.put(ABOVE, capping(false, "ns"));
    var upper = lowered("upper", ABOVE);
    var lamp = element("lamp", "minecraft:lantern", new Position(5, 3, 5), new Position(5, 3, 5));

    assertEquals(List.of(), untold(planned(holding(held), wall(), upper, lamp)));
  }

  @Test
  void aPostThatTurnsOnACellAboveTheSnapshotIsAnUnknownNeighbor() {
    // The snapshot reads the sixteen layers from y 0, so nothing is known above y 15.
    var lower = new Position(5, 14, 5);
    var high = new Position(5, 15, 5);
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(4, 14, 5), STONE);
    held.put(new Position(6, 14, 5), STONE);
    held.put(new Position(4, 15, 5), STONE);
    held.put(new Position(6, 15, 5), STONE);
    held.put(high, capping(false, "we"));
    var north = element("north", "minecraft:stone", new Position(5, 15, 4), new Position(5, 15, 4));
    var south = element("south", "minecraft:stone", new Position(5, 15, 6), new Position(5, 15, 6));

    assertEquals(
        List.of("AE5270 unknown_neighbor wall"),
        untold(
            planned(
                holding(held),
                element("wall", WALL, lower, lower),
                lowered("upper", high),
                north,
                south)));
  }

  @Test
  void aWallInPlaceIsJudgedForTheWallsInPlaceOverIt() {
    var held = linedUnder("we");
    held.put(new Position(4, 3, 5), STONE);
    held.put(new Position(6, 3, 5), STONE);
    held.put(new Position(5, 3, 5), capping(false, "we"));
    var middle = lowered("middle", ABOVE);
    var top = lowered("top", new Position(5, 3, 5));
    var lamp = element("lamp", "minecraft:lantern", new Position(5, 4, 5), new Position(5, 4, 5));

    assertEquals(List.of(), untold(planned(holding(held), wall(), middle, top)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), middle, top, lamp)));

    // Over arms in no line a wall is raised whatever is above it, so no wall higher counts.
    held.put(new Position(5, 2, 4), STONE);
    held.put(ABOVE, capping(true, "nwe"));
    var crossed = element("middle", WALL, ABOVE, ABOVE);
    assertEquals(List.of(), untold(planned(holding(held), wall(), crossed, top, lamp)));
  }

  @Test
  void aWallInPlaceWithAnUnreadSideIsReadByTheArmItKeeps() {
    var edge = new Position(15, 1, 5);
    var over = new Position(15, 2, 5);
    var under = element("wall", WALL, edge, edge);
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(14, 2, 5), STONE);
    held.put(over, capping(true, "we"));
    held.put(new Position(15, 3, 5), capping(true, ""));
    var upper = element("upper", WALL, over, over);
    var beside =
        element("beside", "minecraft:stone", new Position(15, 3, 4), new Position(15, 3, 4));

    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), under, upper, beside)));

    // Its east arm is off and stays off, so it is raised whatever stands on it.
    held.put(over, capping(true, "w"));
    assertEquals(List.of(), untold(planned(holding(held), under, upper, beside)));

    // The write takes its north arm, which leaves it lined under air and so lowers it.
    held.remove(new Position(15, 3, 5));
    held.put(new Position(15, 2, 4), STONE);
    held.put(over, capping(true, "nwe"));
    var cut = element("cut", "minecraft:air", new Position(15, 2, 4), new Position(15, 2, 4));
    assertEquals(List.of(), untold(planned(holding(held), under, upper)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), under, upper, cut)));
  }

  @Test
  void aWallTwoUpIsJudgedByTheLineOfTheWallBetween() {
    var held = linedUnder("nswe");
    held.put(new Position(5, 2, 4), STONE);
    held.put(new Position(5, 2, 6), STONE);
    held.put(new Position(5, 3, 4), STONE);
    held.put(new Position(5, 3, 6), STONE);
    held.put(new Position(5, 3, 5), capping(false, "ns"));
    var middle = lowered("middle", ABOVE);
    var top = lowered("top", new Position(5, 3, 5));
    var lamp = element("lamp", "minecraft:lantern", new Position(5, 4, 5), new Position(5, 4, 5));

    assertEquals(List.of(), untold(planned(holding(held), wall(), middle, top)));
    // The top wall covers none of the lowest wall's line and one of the two that the wall between
    // has, which is the line its post decides.
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), middle, top, lamp)));
  }

  @Test
  void aWallAboveThatCanLoseAnArmStillLowersTheLineItKeeps() {
    var edge = new Position(15, 1, 5);
    var under = element("wall", WALL, edge, edge);
    var cut = element("cut", "minecraft:air", new Position(14, 2, 5), new Position(14, 2, 5));
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(15, 1, 4), STONE);
    held.put(new Position(15, 1, 6), STONE);
    held.put(new Position(14, 2, 5), STONE);
    held.put(new Position(15, 2, 5), capping(true, "nsw"));

    assertEquals(List.of(), untold(planned(holding(held), under)));
    // Both lines are open to the wall under it, and the one from north to south is enough.
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, cut)));
  }

  @Test
  void anUnreadSideCountsAtEveryEdgeOfTheReadChunk() {
    var unsettled = List.of("AE5270 unsettled_neighbor wall");

    assertEquals(
        unsettled,
        atAnEdge(new Position(0, 1, 5), new Position(1, 1, 5), new Position(0, 2, 4), "nwe"),
        "west");
    assertEquals(
        unsettled,
        atAnEdge(new Position(5, 1, 0), new Position(5, 1, 1), new Position(4, 2, 0), "nsw"),
        "north");
    assertEquals(
        unsettled,
        atAnEdge(new Position(5, 1, 15), new Position(5, 1, 14), new Position(4, 2, 15), "nsw"),
        "south");
  }

  @Test
  void anArmThatAStairCanGiveTheWallAboveCountsThoughTheStairIsNotWritten() {
    var edge = new Position(15, 1, 5);
    var under = element("wall", WALL, edge, edge);
    var behind = new Position(14, 2, 6);
    var turning =
        new Site.Element(
            "behind",
            new Place.Position("behind.ae", 1, 7),
            new Box(behind, behind),
            STAIR,
            false,
            new TreeMap<>(Map.of("facing", "east")));
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(new Position(14, 1, 5), STONE);
    held.put(new Position(14, 2, 5), stair("north", "straight"));
    held.put(new Position(15, 2, 5), capping(true, "e"));

    assertEquals(List.of(), untold(planned(holding(held), under)));
    // The stair behind turns the one beside the wall above, which can then give that wall the arm
    // that makes its line.
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"), untold(planned(holding(held), under, turning)));
  }

  @Test
  void aWallInPlaceThatEndsIsNotAskedWhatStandsOverIt() {
    var held = lined();
    held.put(new Position(4, 2, 5), STONE);
    held.put(ABOVE, capping(true, "w"));
    held.put(new Position(4, 3, 5), STONE);
    held.put(new Position(6, 3, 5), STONE);
    held.put(new Position(5, 3, 4), STONE);
    held.put(new Position(5, 3, 5), capping(true, "nwe"));
    var upper = element("upper", WALL, ABOVE, ABOVE);
    var cut = element("cut", "minecraft:air", new Position(5, 3, 4), new Position(5, 3, 4));

    assertEquals(List.of(), untold(planned(holding(held), wall(), upper, cut)));

    // With a line, the same wall in place is asked, and the write reaches the wall over it.
    held.put(new Position(6, 2, 5), STONE);
    held.put(ABOVE, capping(true, "we"));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, cut)));
  }

  @Test
  void aWriteThatReachesOverAWallInPlaceUnsettlesTheWallUnderItThoughItsArmsCoverNoLine() {
    var held = lined();
    held.put(new Position(5, 2, 4), STONE);
    held.put(new Position(5, 2, 6), STONE);
    held.put(ABOVE, capping(true, "ns"));
    held.put(new Position(4, 3, 5), STONE);
    held.put(new Position(5, 3, 4), STONE);
    held.put(new Position(5, 3, 6), STONE);
    held.put(new Position(5, 3, 5), capping(true, "nsw"));
    var upper = element("upper", WALL, ABOVE, ABOVE);
    var cut = element("cut", "minecraft:air", new Position(4, 3, 5), new Position(4, 3, 5));

    assertEquals(List.of(), untold(planned(holding(held), wall(), upper)));
    assertEquals(
        List.of("AE5270 unsettled_neighbor wall"),
        untold(planned(holding(held), wall(), upper, cut)));
  }

  // The findings for a wall at an edge of the read chunk, connected at the side away from the edge,
  // under a raised wall with the arms given that a write beside it reaches.
  private static List<String> atAnEdge(Position edge, Position away, Position beside, String arms) {
    var held = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    held.put(away, STONE);
    held.put(new Position(edge.x(), edge.y() + 1, edge.z()), capping(true, arms));
    var under = element("wall", WALL, edge, edge);
    var write = element("beside", "minecraft:stone", beside, beside);

    return untold(planned(holding(held), under, write));
  }

  // A wall lined from west to east, under a wall with the arms given whose post is lowered, with
  // stone at the ends of its own line.
  private static Map<Position, Content> linedUnder(String arms) {
    var held = lined();
    held.put(new Position(4, 2, 5), STONE);
    held.put(new Position(6, 2, 5), STONE);
    held.put(ABOVE, capping(false, arms));
    return held;
  }

  // A wall that the design sets with its post lowered, as a wall that is in place under a line.
  private static Site.Element lowered(String name, Position at) {
    var box = new Box(at, at);
    var place = new Place.Position(name + ".ae", 1, 7);
    return new Site.Element(name, place, box, WALL, false, new TreeMap<>(Map.of("up", "false")));
  }

  // The families with the stair's shape masked, so a stair that holds another shape than the plan
  // gives it is in place.
  private static Map<String, Family> maskedStairs() {
    var families = new LinkedHashMap<>(families());
    var masked = new Mask(List.of("shape"), List.of(), List.of());
    var writes = new Family.Writes(Optional.empty(), masked, List.of(), List.of());
    families.put(STAIR, family(STAIR, writes, families().get(STAIR).behavior()));
    return families;
  }

  // A wall as the block above, raised or not, with `low` arms at the sides named by their letters.
  private static Content capping(boolean up, String connected) {
    var properties = new TreeMap<String, String>();
    properties.put("up", Boolean.toString(up));
    for (Registry.Direction side : SIDES) {
      properties.put(side(side), connected.contains(side(side).substring(0, 1)) ? "low" : "none");
    }
    return new Content.Plain(WALL, properties);
  }
}
