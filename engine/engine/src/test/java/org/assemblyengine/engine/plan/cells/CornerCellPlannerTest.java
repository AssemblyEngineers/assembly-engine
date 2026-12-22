package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.sturdy;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the shape the corner rule gives a stair, as the game's `StairBlock.getStairsShape` gives
/// it.
class CornerCellPlannerTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  private static final String OAK = "minecraft:oak_stairs";

  private static final String BIRCH = "minecraft:birch_stairs";

  // A stair whose family names its corner properties and values differently.
  private static final String ODD = "test:odd_stairs";

  private static final String LADDER = "minecraft:ladder";

  private static final String FENCE = "minecraft:oak_fence";

  private static final List<String> FACINGS = List.of("north", "south", "west", "east");

  private static final List<String> SHAPES =
      List.of("straight", "inner_left", "inner_right", "outer_left", "outer_right");

  private static final List<String> ODD_FORMS =
      List.of("flat", "in_left", "in_right", "out_left", "out_right");

  private static final Position AT = new Position(5, 1, 5);

  // A stair's states, with the shape values given.
  private static Registry.States stair(List<String> shapes) {
    return new Registry.States(
        Map.of("facing", FACINGS, "half", List.of("bottom", "top"), "shape", shapes),
        Map.of("facing", "north", "half", "bottom", "shape", "straight"));
  }

  // The full faces of a stair, as far as these tests read them: the side it faces when straight,
  // and
  // the side to its left as well when it is an inner left corner facing north.
  private static Registry.Traits faces() {
    return new Registry.Traits(
        false,
        List.of(),
        List.of(),
        List.of(
            new Registry.FaceRule(
                List.of(Registry.Direction.NORTH), Map.of("facing", "north", "shape", "straight")),
            new Registry.FaceRule(
                List.of(Registry.Direction.NORTH, Registry.Direction.WEST),
                Map.of("facing", "north", "shape", "inner_left"))),
        false,
        false);
  }

  private static Registry registry(List<String> shapes) {
    var blocks = new LinkedHashMap<>(sturdy().blocks());
    blocks.put(OAK, RegistryFixtures.family(stair(shapes), faces()));
    blocks.put(BIRCH, RegistryFixtures.family(stair(shapes), faces()));
    blocks.put(
        ODD,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("toward", FACINGS, "level", List.of("bottom", "top"), "form", ODD_FORMS),
                Map.of("toward", "north", "level", "bottom", "form", "flat"))));
    blocks.put(
        LADDER,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", FACINGS, "half", List.of("bottom", "top")),
                Map.of("facing", "north", "half", "bottom"))));
    blocks.put(
        FENCE,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("east", List.of("true", "false")), Map.of("east", "false"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The registry with an oak stair of these facings and shapes and no sturdy face.
  private static Registry withOak(List<String> facings, List<String> shapes) {
    var blocks = new LinkedHashMap<>(registry(SHAPES).blocks());
    blocks.put(
        OAK,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", facings, "half", List.of("bottom", "top"), "shape", shapes),
                Map.of("facing", "north", "half", "bottom", "shape", "straight"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static Family cornered(String block) {
    var corner =
        new Corner(
            "shape",
            "facing",
            "half",
            "straight",
            "inner_left",
            "inner_right",
            "outer_left",
            "outer_right");
    var writes =
        new Family.Writes(
            Optional.empty(),
            new Mask(List.of("shape"), List.of(), List.of()),
            List.of(),
            List.of());
    var behavior =
        new Family.Behavior(
            new TreeMap<>(), Optional.empty(), Optional.empty(), false, Optional.of(corner));
    return family(block, writes, behavior);
  }

  private static Family odd() {
    var corner =
        new Corner(
            "form", "toward", "level", "flat", "in_left", "in_right", "out_left", "out_right");
    var writes =
        new Family.Writes(
            Optional.empty(),
            new Mask(List.of("form"), List.of(), List.of()),
            List.of(),
            List.of());
    var behavior =
        new Family.Behavior(
            new TreeMap<>(), Optional.empty(), Optional.empty(), false, Optional.of(corner));
    return family(ODD, writes, behavior);
  }

  private static Map<String, Family> stairs() {
    var rules = new TreeMap<String, Connection>();
    rules.put(
        "east",
        new Connection(
            Registry.Direction.EAST,
            "true",
            "false",
            List.of(any(FENCE), new Connection.Neighbor.Sturdy(Registry.Direction.WEST))));
    return Map.of(
        OAK, cornered(OAK), BIRCH, cornered(BIRCH), ODD, odd(), FENCE, family(FENCE, rules));
  }

  private static Content of(String block, String facing, String half) {
    return new Content.Plain(block, Map.of("facing", facing, "half", half, "shape", "straight"));
  }

  private static Content stairFacing(String facing) {
    return of(OAK, facing, "bottom");
  }

  private static Map<String, String> state(String facing, String half, String shape) {
    return Map.of("facing", facing, "half", half, "shape", shape);
  }

  // The plan of one lowered element that sets the cells, against a snapshot.
  private static Map<Position, Content> planned(
      Registry registry, StoredSnapshot snapshot, Map<Position, Lowered.SetCell> cells) {
    var planned = predicted(registry, stairs(), snapshot, List.of(composed("run", cells)));
    var to = new TreeMap<Position, Content>(Coordinates.BOTTOM_UP);
    for (WriteCell cell : planned.cells()) {
      to.put(cell.at(), cell.to());
    }
    return to;
  }

  // The shape of a bottom stair facing `facing` set at `at`, whose neighbors the snapshot holds.
  private static String shape(Position at, String facing, Map<Position, Content> held) {
    var cells = Map.of(at, owned("run", OAK, state(facing, "bottom", "straight")));
    return planned(registry(SHAPES), holding(held), cells).get(at).properties().get("shape");
  }

  private static Position north(Position at) {
    return new Position(at.x(), at.y(), at.z() - 1);
  }

  private static Position south(Position at) {
    return new Position(at.x(), at.y(), at.z() + 1);
  }

  private static Position west(Position at) {
    return new Position(at.x() - 1, at.y(), at.z());
  }

  private static Position east(Position at) {
    return new Position(at.x() + 1, at.y(), at.z());
  }

  @Test
  void aStairInFrontThatTurnsGivesAnOuterCorner() {
    assertEquals("outer_left", shape(AT, "north", Map.of(north(AT), stairFacing("west"))));
    assertEquals("outer_right", shape(AT, "north", Map.of(north(AT), stairFacing("east"))));
    assertEquals("outer_left", shape(AT, "south", Map.of(south(AT), stairFacing("east"))));
    assertEquals("outer_right", shape(AT, "south", Map.of(south(AT), stairFacing("west"))));
    assertEquals("outer_left", shape(AT, "west", Map.of(west(AT), stairFacing("south"))));
    assertEquals("outer_right", shape(AT, "west", Map.of(west(AT), stairFacing("north"))));
    assertEquals("outer_left", shape(AT, "east", Map.of(east(AT), stairFacing("north"))));
    assertEquals("outer_right", shape(AT, "east", Map.of(east(AT), stairFacing("south"))));
  }

  @Test
  void aStairInBackThatTurnsGivesAnInnerCorner() {
    assertEquals("inner_left", shape(AT, "north", Map.of(south(AT), stairFacing("west"))));
    assertEquals("inner_right", shape(AT, "north", Map.of(south(AT), stairFacing("east"))));
    assertEquals("inner_left", shape(AT, "south", Map.of(north(AT), stairFacing("east"))));
    assertEquals("inner_right", shape(AT, "south", Map.of(north(AT), stairFacing("west"))));
    assertEquals("inner_left", shape(AT, "west", Map.of(east(AT), stairFacing("south"))));
    assertEquals("inner_right", shape(AT, "west", Map.of(east(AT), stairFacing("north"))));
    assertEquals("inner_left", shape(AT, "east", Map.of(west(AT), stairFacing("north"))));
    assertEquals("inner_right", shape(AT, "east", Map.of(west(AT), stairFacing("south"))));
  }

  @Test
  void aStairInLineOnTheFarSideKeepsTheRunStraight() {
    // In front a stair turns west, and east of the block the run goes on facing north.
    assertEquals(
        "straight",
        shape(AT, "north", Map.of(north(AT), stairFacing("west"), east(AT), stairFacing("north"))));
    // In back a stair turns west, and west of the block the run goes on facing north.
    assertEquals(
        "straight",
        shape(AT, "north", Map.of(south(AT), stairFacing("west"), west(AT), stairFacing("north"))));
    // The front is read first. When it is kept out by the run, the back still counts.
    assertEquals(
        "inner_left",
        shape(
            AT,
            "north",
            Map.of(
                north(AT), stairFacing("west"),
                east(AT), stairFacing("north"),
                south(AT), stairFacing("west"))));
    assertEquals(
        "outer_left",
        shape(AT, "north", Map.of(north(AT), stairFacing("west"), south(AT), stairFacing("east"))));
  }

  @Test
  void onlyABlockWithACornerInTheSameHalfIsAPartner() {
    var front = north(AT);
    assertEquals("straight", shape(AT, "north", Map.of(front, of(OAK, "west", "top"))));
    assertEquals(
        "straight",
        shape(
            AT,
            "north",
            Map.of(front, new Content.Plain(LADDER, Map.of("facing", "west", "half", "bottom")))));
    assertEquals("straight", shape(AT, "north", Map.of(front, stairFacing("north"))));
    assertEquals("straight", shape(AT, "north", Map.of(front, stairFacing("south"))));
    assertEquals("outer_left", shape(AT, "north", Map.of(front, of(BIRCH, "west", "bottom"))));
  }

  @Test
  void onlyAStairThatFacesAlongTheRunInTheSameHalfKeepsTheCornerOut() {
    // In front a stair turns west. The stair east of the block faces another way.
    assertEquals(
        "outer_left",
        shape(AT, "north", Map.of(north(AT), stairFacing("west"), east(AT), stairFacing("east"))));
    // It faces the way the block does, in the other half.
    assertEquals(
        "outer_left",
        shape(
            AT,
            "north",
            Map.of(north(AT), stairFacing("west"), east(AT), of(OAK, "north", "top"))));
  }

  @Test
  void eachStairIsReadByThePropertiesItsOwnFamilyNames() {
    var front = new Content.Plain(ODD, Map.of("toward", "west", "level", "bottom", "form", "flat"));
    assertEquals("outer_left", shape(AT, "north", Map.of(north(AT), front)));

    var cells =
        Map.of(AT, owned("run", ODD, Map.of("toward", "north", "level", "bottom", "form", "flat")));
    var snapshot = holding(Map.of(north(AT), stairFacing("west")));
    assertEquals(
        "out_left", planned(registry(SHAPES), snapshot, cells).get(AT).properties().get("form"));
  }

  @Test
  void theTopHalfTurnsAsTheBottomHalfDoes() {
    var cells = Map.of(AT, owned("run", OAK, state("north", "top", "straight")));
    var snapshot = holding(Map.of(north(AT), of(OAK, "west", "top")));

    assertEquals(
        "outer_left", planned(registry(SHAPES), snapshot, cells).get(AT).properties().get("shape"));
  }

  @Test
  void aRunTurnsFromTheStairsTheDesignSetsWhateverTheOrder() {
    var cells =
        Map.of(
            AT,
            owned("run", OAK, state("north", "bottom", "straight")),
            north(AT),
            owned("run", OAK, state("west", "bottom", "straight")),
            west(north(AT)),
            owned("run", OAK, state("west", "bottom", "straight")),
            south(AT),
            owned("run", OAK, state("north", "bottom", "straight")));

    Map<Position, Content> to = planned(registry(SHAPES), AIR_ONLY, cells);

    assertEquals("outer_left", to.get(AT).properties().get("shape"));
    assertEquals("straight", to.get(north(AT)).properties().get("shape"));
    assertEquals("straight", to.get(west(north(AT))).properties().get("shape"));
    assertEquals("straight", to.get(south(AT)).properties().get("shape"));
  }

  @Test
  void aCellWithNoContentLeavesTheShapeAsTheDesignSetsIt() {
    // The snapshot holds one chunk, so the cells at x 16 are unknown.
    var edge = new Position(15, 1, 5);
    var kept = state("east", "bottom", "outer_left");
    var front = planned(registry(SHAPES), AIR_ONLY, Map.of(edge, owned("run", OAK, kept)));
    assertEquals("outer_left", front.get(edge).properties().get("shape"));

    // The cell in front turns, and the cell on the side opposite to where it faces is unknown.
    var turns = holding(Map.of(north(edge), stairFacing("west")));
    var side = state("north", "bottom", "inner_right");
    var turned = planned(registry(SHAPES), turns, Map.of(edge, owned("run", OAK, side)));
    assertEquals("inner_right", turned.get(edge).properties().get("shape"));

    // The front is air, and the cell in back is unknown.
    var back = state("west", "bottom", "outer_right");
    var behind = planned(registry(SHAPES), AIR_ONLY, Map.of(edge, owned("run", OAK, back)));
    assertEquals("outer_right", behind.get(edge).properties().get("shape"));

    // The corner holds from the cells before the unknown one is needed.
    var holds = holding(Map.of(west(edge), stairFacing("south")));
    var decided = planned(registry(SHAPES), holds, Map.of(edge, owned("run", OAK, back)));
    assertEquals("outer_left", decided.get(edge).properties().get("shape"));
  }

  @Test
  void aShapeTheDumpDoesNotGiveIsNotPredicted() {
    var cells = Map.of(AT, owned("run", OAK, state("north", "bottom", "straight")));
    var snapshot = holding(Map.of(north(AT), stairFacing("west")));
    Registry registry = withOak(FACINGS, List.of("straight", "outer_left"));

    Map<Position, Content> to = planned(registry, snapshot, cells);

    assertEquals("straight", to.get(AT).properties().get("shape"));
  }

  @Test
  void aBlockThatFacesNoSideKeepsItsShape() {
    var cells = Map.of(AT, owned("run", OAK, state("up", "bottom", "outer_right")));
    var facings = List.of("north", "south", "west", "east", "up");

    Map<Position, Content> to = planned(withOak(facings, SHAPES), AIR_ONLY, cells);

    assertEquals("outer_right", to.get(AT).properties().get("shape"));
  }

  @Test
  void aFenceConnectsToTheFullFaceOfAnInnerCorner() {
    // The stair faces north and a stair behind it turns it inward to the left, which gives its west
    // face, toward the fence, the full square.
    var fence = west(AT);
    var cells =
        Map.of(
            fence,
            owned("run", FENCE, Map.of("east", "false")),
            AT,
            owned("run", OAK, state("north", "bottom", "straight")),
            south(AT),
            owned("run", OAK, state("west", "bottom", "straight")));

    Map<Position, Content> to = planned(registry(SHAPES), AIR_ONLY, cells);

    assertEquals("inner_left", to.get(AT).properties().get("shape"));
    assertEquals("true", to.get(fence).properties().get("east"));
  }
}
