package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.designed;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PartPayloads;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.Corner;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Post;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.physics.Physics;
import org.junit.jupiter.api.Test;

/// Checks that captured data reconstructs lazy design cells independently of its inputs.
class DesignRecipeTest {
  @Test
  void roundTripsComposedCellsAndHeld() {
    var at = new Position(0, 0, 0);
    var wall = element("wall", "minecraft:stone", at, at);
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(wall),
            List.of(),
            List.of(new Box(at, at)),
            List.of());
    var planned = designed(site, PlanData.airChunk(), PlanData.supported(), Map.of(), List.of());
    var original = new LazyDesign(planned.design());
    var restored = roundTrip(original.recipe().orElseThrow());

    assertFalse(original.isWorkedOut());
    assertFalse(restored.isWorkedOut());
    var expected =
        new DesignCells.Owned(
            0, 0, 0, 1, DesignCells.Role.WRITE, "minecraft:stone", Map.of(), "wall", true, false);
    assertEquals(List.of(expected), restored.get().runs());
    assertEquals(List.of(expected), original.get().runs());
    assertSame(restored.get(), restored.get());
  }

  @Test
  void onlyTheWinningSparseContributionAdmitsWaterAfterReopening() {
    var first = new Position(0, 0, 0);
    var second = new Position(1, 0, 0);
    var cells = new TreeMap<>(Map.of(first, WriteCell.AIR, second, WriteCell.AIR));
    var flow = new RecipeData.SparseElement("flow", cells, Set.of(first, second));
    var dry = new RecipeData.SparseElement("dry", cells);
    var shared = new TreeMap<Position, RecipeData.Shared>();
    shared.put(first, new RecipeData.Shared.Won("flow", WriteCell.AIR));
    shared.put(second, new RecipeData.Shared.Won("dry", WriteCell.AIR));
    var water = new Content.Plain("minecraft:water", Map.of("level", "6"));
    var recipe =
        new RecipeData(
            List.of(),
            List.of(flow, dry),
            shared,
            List.of(),
            List.of("flow", "dry"),
            Set.of(),
            CellPlannerFixtures.holding(Map.of(first, water, second, water)),
            PlanData.supported(),
            FamilyDeclarations.NONE);
    var runs = roundTrip(recipe).get().runs();
    assertTrue(((DesignCells.Owned) runs.getFirst()).inPlace());
    assertFalse(((DesignCells.Owned) runs.getLast()).inPlace());
  }

  @Test
  void reconstructsSparseCellsConflictsClearAndInPlace() {
    var ash = element("ash", "minecraft:stone", new Position(0, 0, 0), new Position(2, 0, 0));
    var elm = element("elm", "minecraft:dirt", new Position(2, 0, 0), new Position(3, 0, 0));
    var pit = element("pit", "minecraft:air", new Position(8, 0, 0), new Position(8, 0, 0));
    var inPlace =
        element("existing", "minecraft:stone", new Position(10, 0, 0), new Position(10, 0, 0));
    var sparseAt = new Position(6, 0, 0);
    var sparse =
        CellPlannerFixtures.composed(
            "sparse",
            Map.of(sparseAt, CellPlannerFixtures.owned("sparse", "minecraft:stone", Map.of())));
    var lowered = List.<Lowered>of(sparse);
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(ash, elm, pit, inPlace),
            List.of(sparse.element()),
            List.of(),
            List.of());
    var snapshot =
        CellPlannerFixtures.holding(
            Map.of(new Position(8, 0, 0), PlanData.STONE, new Position(10, 0, 0), PlanData.STONE));
    var planned = designed(site, snapshot, PlanData.supported(), Map.of(), lowered);
    var restored = roundTrip((DesignRecipe) planned.design());
    assertEquals(
        List.of(
            new DesignCells.Owned(
                0,
                0,
                0,
                2,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "ash",
                true,
                false),
            new DesignCells.Conflict(2, 0, 0, 1, List.of("ash", "elm")),
            new DesignCells.Owned(
                3, 0, 0, 1, DesignCells.Role.WRITE, "minecraft:dirt", Map.of(), "elm", true, false),
            new DesignCells.Owned(
                6,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "sparse",
                false,
                false),
            new DesignCells.Owned(
                8, 0, 0, 1, DesignCells.Role.CLEAR, "minecraft:air", Map.of(), "pit", false, false),
            new DesignCells.Owned(
                10,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:stone",
                Map.of(),
                "existing",
                false,
                true)),
        restored.get().runs());
  }

  @Test
  void preservesSettingSubsetAndUnknownNeighbors() {
    var at = new Position(14, 0, 0);
    var neighbor = new Position(15, 0, 0);
    var fence =
        new RecipeData.BoxElement("fence", new Box(at, at), block(CellPlannerFixtures.FENCE));
    var excluded =
        new RecipeData.BoxElement(
            "excluded", new Box(neighbor, neighbor), block("minecraft:stone"));
    var rules = new TreeMap<String, Connection>();
    rules.put(
        "east",
        new Connection(
            Registry.Direction.EAST,
            "true",
            "false",
            List.of(CellPlannerFixtures.any("minecraft:stone"))));
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of(CellPlannerFixtures.FENCE, rules),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of());
    var recipe =
        new RecipeData(
            List.of(fence, excluded),
            List.of(),
            new TreeMap<>(),
            List.of("fence"),
            List.of(),
            Set.of(),
            PlanData.airChunk(),
            CellPlannerFixtures.fenced(),
            families);
    var design = roundTrip(recipe);
    assertEquals(
        "false", ((DesignCells.Owned) design.get().runs().getFirst()).properties().get("east"));
    var edge = new Position(15, 1, 1);
    var defaults =
        new Composition.Block(
            CellPlannerFixtures.FENCE,
            Optional.empty(),
            Map.of("east", "true", "west", "false"),
            Optional.empty(),
            Optional.empty());
    var edgeBox = new RecipeData.BoxElement("edge", new Box(edge, edge), defaults);
    var edgeRecipe =
        new RecipeData(
            List.of(edgeBox),
            List.of(),
            new TreeMap<>(),
            List.of("edge"),
            List.of(),
            Set.of(),
            PlanData.airChunk(),
            CellPlannerFixtures.fenced(),
            families);
    var edgeRun = (DesignCells.Owned) roundTrip(edgeRecipe).get().runs().getFirst();
    assertEquals("true", edgeRun.properties().get("east"));
  }

  @Test
  void retainsPredictionInputsAfterMutation() {
    var other = new TreeMap<String, String>();
    other.put("half", "upper");
    var block =
        new Composition.Block(
            "minecraft:stone", Optional.empty(), Map.of(), Optional.empty(), Optional.of(other));
    var at = new Position(0, 0, 0);
    var box = new RecipeData.BoxElement("wall", new Box(at, at), block);
    other.put("half", "lower");
    assertEquals("upper", box.block().other().orElseThrow().get("half"));
    var when = new TreeMap<String, String>();
    when.put("axis", "y");
    var rules = new TreeMap<String, Connection>();
    rules.put(
        "east",
        new Connection(
            Registry.Direction.EAST,
            "true",
            "false",
            List.of(new Connection.Neighbor.Block("minecraft:oak_log", when))));
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of(CellPlannerFixtures.FENCE, rules),
            Map.of(),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of());
    var captured =
        new RecipeData(
            List.of(),
            List.of(),
            new TreeMap<>(),
            List.of(),
            List.of(),
            Set.of(),
            PlanData.airChunk(),
            PlanData.supported(),
            families);
    when.put("axis", "x");
    rules.clear();
    var neighbor =
        (Connection.Neighbor.Block)
            captured
                .families()
                .connections()
                .get(CellPlannerFixtures.FENCE)
                .get("east")
                .neighbors()
                .getFirst();
    assertEquals(Map.of("axis", "y"), neighbor.when());
  }

  @Test
  void reconstructsConnectionPrediction() {
    var at = new Position(1, 0, 0);
    var fence = element("fence", CellPlannerFixtures.FENCE, at, at);
    var rule =
        new Connection(
            Registry.Direction.WEST,
            "true",
            "false",
            List.of(CellPlannerFixtures.any("minecraft:stone")));
    var planned =
        designed(
            PlanData.site(fence),
            CellPlannerFixtures.holding(Map.of(new Position(0, 0, 0), PlanData.STONE)),
            CellPlannerFixtures.fenced(),
            Map.of(
                CellPlannerFixtures.FENCE,
                CellPlannerFixtures.unmasked(CellPlannerFixtures.FENCE, Map.of("west", rule))),
            List.of());
    var restored = roundTrip((DesignRecipe) planned.design());
    assertEquals(
        "true", ((DesignCells.Owned) restored.get().runs().getFirst()).properties().get("west"));
  }

  @Test
  void aCapturedRecipeKeepsTheCornersAndTheCoveredValues() {
    var stair = new Position(3, 0, 3);
    var wall = new Position(8, 0, 3);
    var north = Map.of("facing", "north", "half", "bottom", "shape", "straight");
    var west = Map.of("facing", "west", "half", "bottom", "shape", "straight");
    var cells =
        CellPlannerFixtures.composed(
            "run",
            Map.of(
                stair,
                CellPlannerFixtures.owned("run", "test:stairs", north),
                new Position(3, 0, 2),
                CellPlannerFixtures.owned("run", "test:stairs", west),
                wall,
                CellPlannerFixtures.owned("run", "test:wall", Map.of("east", "none")),
                new Position(9, 0, 3),
                CellPlannerFixtures.owned("run", "minecraft:stone", Map.of()),
                new Position(8, 1, 3),
                CellPlannerFixtures.owned("run", "minecraft:stone", Map.of())));
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(cells.element()),
            List.of(),
            List.of());
    var planned =
        designed(
            site,
            PlanData.airChunk(),
            stairsAndWall(),
            Map.of("test:stairs", cornered(), "test:wall", coveringWall()),
            List.of(cells));

    var runs = ((DesignRecipe) planned.design()).design().get().runs();

    assertEquals("outer_left", propertiesAt(runs, stair).get("shape"));
    assertEquals("tall", propertiesAt(runs, wall).get("east"));
  }

  private static Registry stairsAndWall() {
    var blocks = new LinkedHashMap<>(CellPlannerFixtures.sturdy().blocks());
    var sides = List.of("north", "south", "west", "east");
    var shapes = List.of("straight", "inner_left", "inner_right", "outer_left", "outer_right");
    blocks.put(
        "test:stairs",
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", sides, "half", List.of("bottom", "top"), "shape", shapes),
                Map.of("facing", "north", "half", "bottom", "shape", "straight"))));
    blocks.put(
        "test:wall",
        RegistryFixtures.family(
            new Registry.States(
                Map.of("east", List.of("none", "low", "tall")), Map.of("east", "none"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  private static Family cornered() {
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
    return CellPlannerFixtures.family("test:stairs", writes, behavior);
  }

  private static Family coveringWall() {
    var rule =
        new Connection(
            Registry.Direction.EAST,
            "low",
            "none",
            List.of(CellPlannerFixtures.any("minecraft:stone")),
            Optional.of("tall"));
    return CellPlannerFixtures.family("test:wall", Map.of("east", rule));
  }

  private static Map<String, String> propertiesAt(List<DesignCells.Run> runs, Position at) {
    return runs.stream()
        .map(DesignCells.Owned.class::cast)
        .filter(run -> run.x() == at.x() && run.y() == at.y() && run.z() == at.z())
        .findFirst()
        .orElseThrow()
        .properties();
  }

  @Test
  void reconstructsRecursivePostPrediction() {
    var shapes = List.of("none", "low", "tall");
    var defaults =
        Map.of("up", "true", "north", "none", "south", "none", "east", "none", "west", "none");
    var states =
        new Registry.States(
            Map.of(
                "up",
                List.of("true", "false"),
                "north",
                shapes,
                "south",
                shapes,
                "east",
                shapes,
                "west",
                shapes),
            defaults);
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    blocks.put("test:wall", RegistryFixtures.family(states));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
    var rules = new TreeMap<String, Connection>();
    for (var direction :
        List.of(
            Registry.Direction.NORTH,
            Registry.Direction.SOUTH,
            Registry.Direction.EAST,
            Registry.Direction.WEST)) {
      rules.put(
          direction.name().toLowerCase(java.util.Locale.ROOT),
          new Connection(direction, "low", "none", List.of(CellPlannerFixtures.any("test:wall"))));
    }
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of("test:wall", rules),
            Map.of(),
            Map.of("test:wall", new Post("up", "true", "false")),
            Set.of(),
            Map.of(),
            Map.of());
    var low = new Position(1, 1, 1);
    var high = new Position(3, 2, 1);
    var wall =
        new RecipeData.BoxElement(
            "wall",
            new Box(low, high),
            new Composition.Block(
                "test:wall", Optional.empty(), defaults, Optional.empty(), Optional.empty()));
    var recipe =
        new RecipeData(
            List.of(wall),
            List.of(),
            new TreeMap<>(),
            List.of("wall"),
            List.of(),
            Set.of(),
            PlanData.airChunk(),
            registry,
            families);
    var restored = roundTrip(recipe);
    var middle =
        restored.get().runs().stream()
            .map(DesignCells.Owned.class::cast)
            .filter(run -> run.x() == 2 && run.y() == 1)
            .findFirst()
            .orElseThrow();
    assertEquals("false", middle.properties().get("up"));
  }

  @Test
  void reconstructsLeafDistancePrediction() {
    var leafStates =
        new Registry.States(
            Map.of(
                "distance",
                List.of("1", "2", "3", "4", "5", "6", "7"),
                "persistent",
                List.of("true", "false")),
            Map.of("distance", "7", "persistent", "false"));
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    blocks.put("test:leaf", RegistryFixtures.family(leafStates));
    blocks.put("test:log", RegistryFixtures.family(new Registry.States(Map.of(), Map.of())));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
    var families =
        new FamilyDeclarations(
            Map.of(),
            Map.of(),
            Map.of(
                "test:leaf", new Physics(Physics.Role.LEAF, Map.of("persistent", "true")),
                "test:log", new Physics(Physics.Role.LOG, Map.of())),
            Map.of(),
            Set.of(),
            Map.of(),
            Map.of());
    var logAt = new Position(1, 1, 1);
    var leafAt = new Position(2, 1, 1);
    var log = new RecipeData.BoxElement("log", new Box(logAt, logAt), block("test:log"));
    var leaf =
        new RecipeData.BoxElement(
            "leaf",
            new Box(leafAt, leafAt),
            new Composition.Block(
                "test:leaf",
                Optional.empty(),
                leafStates.defaults(),
                Optional.empty(),
                Optional.empty()));
    var recipe =
        new RecipeData(
            List.of(log, leaf),
            List.of(),
            new TreeMap<>(),
            List.of("log", "leaf"),
            List.of(),
            Set.of(),
            PlanData.airChunk(),
            registry,
            families);
    var restored = roundTrip(recipe);
    assertEquals(
        "1", ((DesignCells.Owned) restored.get().runs().getLast()).properties().get("distance"));
  }

  @Test
  void staysLazyAndCompact() {
    var huge =
        element(
            "huge",
            "minecraft:stone",
            new Position(0, 0, 0),
            new Position(1_000_000, 1_000_000, 1_000_000));
    var registry = PlanData.supported();
    var composition =
        Composition.of(
            registry,
            Map.of(),
            Map.of(),
            List.of(huge),
            List.of(),
            new PartPayloads(registry, Map.of(), Map.of()));
    var recipe =
        RecipeCapture.of(
            List.of(huge),
            List.of(),
            composition,
            List.of("huge"),
            List.of(),
            Set.of(),
            new CellPlanner.Stored(PlanData.airChunk(), registry),
            FamilyDeclarations.NONE);
    var design = recipe.design();
    assertFalse(design.isWorkedOut());
    assertSame(recipe, design.recipe().orElseThrow());
  }

  @Test
  void distinguishesAbsentAndEmptyDesign() {
    var absent = new EditorResult.Bound(List.of(), List.of());
    var recipe = data(List.of(), List.of(), Set.of());
    var present = new EditorResult.Bound(List.of(), List.of(), Optional.of(recipe.design()));
    assertTrue(absent.recipe().isEmpty());
    assertSame(recipe, present.recipe().orElseThrow());
    assertEquals(DesignCells.NONE, present.design().orElseThrow().get());
  }

  private static Composition.Block block(String id) {
    return new Composition.Block(
        id, Optional.empty(), Map.of(), Optional.empty(), Optional.empty());
  }

  private static LazyDesign roundTrip(DesignRecipe recipe) {
    return Engine.decodeDesignRecipe(Engine.encodeDesignRecipe(recipe)).design();
  }

  private static RecipeData data(
      List<RecipeData.BoxElement> boxes, List<String> setting, Set<String> held) {
    return new RecipeData(
        boxes,
        List.of(),
        new TreeMap<>(),
        setting,
        List.of(),
        held,
        PlanData.airChunk(),
        PlanData.supported(),
        FamilyDeclarations.NONE);
  }
}
