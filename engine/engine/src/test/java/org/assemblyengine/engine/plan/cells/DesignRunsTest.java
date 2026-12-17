package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.GRASS;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.FENCE;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.designed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.fenced;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.set;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.unmasked;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the design cells of a plan: every cell an element sets, once, as maximal runs, with the
/// planned content, whether the world holds it already, and whether the owner is held out of the
/// plan, and the cells where contenders conflict.
class DesignRunsTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();
  private static final String AIR = "minecraft:air";
  private static final String STONE_ID = "minecraft:stone";
  private static final String DIRT_ID = "minecraft:dirt";

  private static Site site(List<Box> protections, List<Lowered> lowered, Site.Element... elements) {
    return new Site(
        "minecraft:overworld",
        PlanData.BOUNDS,
        List.of(elements),
        lowered.stream().map(Lowered::element).toList(),
        protections,
        List.of());
  }

  private static CellPlanner.Designed designedBy(
      StoredSnapshot snapshot,
      List<Box> protections,
      List<Lowered> lowered,
      Site.Element... elements) {
    return designed(
        site(protections, lowered, elements), snapshot, PlanData.supported(), Map.of(), lowered);
  }

  private static DesignCells design(
      StoredSnapshot snapshot, List<Lowered> lowered, Site.Element... elements) {
    return designedBy(snapshot, List.of(), lowered, elements).design().get();
  }

  private static DesignCells.Owned write(
      long x, long y, long z, long length, String block, String owner) {
    return new DesignCells.Owned(
        x, y, z, length, DesignCells.Role.WRITE, block, Map.of(), owner, false, false);
  }

  private static DesignCells.Owned inPlace(DesignCells.Owned run) {
    return new DesignCells.Owned(
        run.x(),
        run.y(),
        run.z(),
        run.length(),
        run.role(),
        run.block(),
        run.properties(),
        run.owner(),
        run.held(),
        true);
  }

  private static DesignCells.Owned held(DesignCells.Owned run) {
    return new DesignCells.Owned(
        run.x(),
        run.y(),
        run.z(),
        run.length(),
        run.role(),
        run.block(),
        run.properties(),
        run.owner(),
        true,
        false);
  }

  private static Lowered.SetCell scoped(String element, String block) {
    var role = new PlanCell.Role("fixture.shapes:surface", "surface", true);
    return new Lowered.SetCell(
        block,
        Map.of(),
        Optional.of(new PlanCell.Owner(element, role)),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  @Test
  void aCellsElementIsOneRunForEachRowOfItsBox() {
    var floor = element("floor", STONE_ID, new Position(0, 0, 0), new Position(2, 0, 1));

    DesignCells design = design(AIR_ONLY, List.of(), floor);

    assertEquals(
        List.of(write(0, 0, 0, 3, STONE_ID, "floor"), write(0, 0, 1, 3, STONE_ID, "floor")),
        design.runs());
  }

  @Test
  void aCellTheWorldHoldsAlreadyIsInPlaceAndSplitsTheRunAroundIt() {
    var snapshot = holding(Map.of(new Position(1, 0, 0), STONE));
    var floor = element("floor", STONE_ID, new Position(0, 0, 0), new Position(2, 0, 0));

    DesignCells design = design(snapshot, List.of(), floor);

    assertEquals(
        List.of(
            write(0, 0, 0, 1, STONE_ID, "floor"),
            inPlace(write(1, 0, 0, 1, STONE_ID, "floor")),
            write(2, 0, 0, 1, STONE_ID, "floor")),
        design.runs());
  }

  @Test
  void aCellThatDiffersOnlyInAPropertyTheMaskNamesIsInPlaceWithThePlannedContent() {
    var at = new Position(0, 0, 0);
    var snapshot = holding(Map.of(at, new Content.Plain(GRASS.block(), Map.of("snowy", "true"))));
    var lawn = element("lawn", GRASS.block(), at, at);
    var masked = new Mask(List.of("snowy"), List.of(), List.of());
    var unmaskedFamily = new Mask(List.of(), List.of(), List.of());

    for (Mask mask : List.of(masked, unmaskedFamily)) {
      var families = Map.of(GRASS.block(), maskedFamily(mask));
      var lowered = List.<Lowered>of();
      DesignCells design =
          designed(
                  site(List.of(), lowered, lawn), snapshot, PlanData.supported(), families, lowered)
              .design()
              .get();

      // The content is the planned one, with `snowy` false as the family's default, whatever the
      // world holds; only the mask decides whether the cell is in place.
      var expected =
          new DesignCells.Owned(
              0,
              0,
              0,
              1,
              DesignCells.Role.WRITE,
              GRASS.block(),
              Map.of("snowy", "false"),
              "lawn",
              false,
              mask.equals(masked));
      assertEquals(List.of(expected), design.runs());
    }
  }

  private static Family maskedFamily(Mask mask) {
    return family(
        GRASS.block(),
        new Family.Writes(Optional.empty(), mask, List.of(), List.of()),
        new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false));
  }

  @Test
  void aCellSetToAirIsAClearWithNoPropertiesAndIsInPlaceWhenTheWorldIsAir() {
    var pit = element("pit", AIR, new Position(0, 0, 0), new Position(1, 0, 0));
    var snapshot = holding(Map.of(new Position(0, 0, 0), STONE));

    DesignCells design = design(snapshot, List.of(), pit);

    assertEquals(
        List.of(
            new DesignCells.Owned(
                0, 0, 0, 1, DesignCells.Role.CLEAR, AIR, Map.of(), "pit", false, false),
            new DesignCells.Owned(
                1, 0, 0, 1, DesignCells.Role.CLEAR, AIR, Map.of(), "pit", false, true)),
        design.runs());
  }

  @Test
  void aClearHasNoPropertiesWhateverTheRegistryGivesAirByDefault() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    var levels = new Registry.States(Map.of("level", List.of("0", "1")), Map.of("level", "0"));
    blocks.put(AIR, RegistryFixtures.family(levels));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var pit = element("pit", AIR, new Position(0, 0, 0), new Position(0, 0, 0));
    var lowered = List.<Lowered>of();

    DesignCells design =
        designed(site(List.of(), lowered, pit), AIR_ONLY, registry, Map.of(), lowered)
            .design()
            .get();

    assertEquals(
        List.of(
            new DesignCells.Owned(
                0, 0, 0, 1, DesignCells.Role.CLEAR, AIR, Map.of(), "pit", false, false)),
        design.runs());
  }

  @Test
  void anElementHeldOutOfThePlanKeepsItsCellsMarkedHeldAndNeverInPlace() {
    var at = new Position(0, 0, 0);
    // The world holds the stone the element sets, and a protection covers the cell.
    var snapshot = holding(Map.of(at, STONE));
    var wall = element("wall", STONE_ID, at, at);
    var other = element("other", DIRT_ID, new Position(2, 0, 0), new Position(2, 0, 0));

    CellPlanner.Designed designed =
        designedBy(snapshot, List.of(new Box(at, at)), List.of(), wall, other);

    assertEquals(
        List.of(held(write(0, 0, 0, 1, STONE_ID, "wall")), write(2, 0, 0, 1, DIRT_ID, "other")),
        designed.design().get().runs());
    assertEquals(
        List.of(new Position(2, 0, 0)),
        designed.planned().cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void anExtensionElementWithAFindingIsHeldAndKeepsTheContentItsLowererGave() {
    // Glass is not in the registry, so the element has the cause `unlisted_block`.
    Lowered.Composed glass =
        composed(
            "glass", Map.of(new Position(0, 0, 0), owned("glass", "minecraft:glass", Map.of())));

    DesignCells design = design(AIR_ONLY, List.of(glass));

    assertEquals(List.of(held(write(0, 0, 0, 1, "minecraft:glass", "glass"))), design.runs());
  }

  @Test
  void everyContenderOfAConflictIsHeldInEveryRunItOwnsAndTheConflictNamesThemInOrder() {
    // Three elements set x 2: elm, the middle one by name, sets x 2 to 4, ash x 0 to 2, yew x 2.
    var ash = element("ash", STONE_ID, new Position(0, 0, 0), new Position(2, 0, 0));
    var elm = element("elm", DIRT_ID, new Position(2, 0, 0), new Position(4, 0, 0));
    var yew = element("yew", GRASS.block(), new Position(2, 0, 0), new Position(2, 0, 0));
    var apart = element("apart", STONE_ID, new Position(8, 0, 0), new Position(8, 0, 0));

    DesignCells design = design(AIR_ONLY, List.of(), yew, elm, ash, apart);

    assertEquals(
        List.of(
            held(write(0, 0, 0, 2, STONE_ID, "ash")),
            new DesignCells.Conflict(2, 0, 0, 1, List.of("ash", "elm", "yew")),
            held(write(3, 0, 0, 2, DIRT_ID, "elm")),
            write(8, 0, 0, 1, STONE_ID, "apart")),
        design.runs());
  }

  @Test
  void aCellTheElementsClaimedByTheIndexIsHeldFromTheSecondRoundOn() {
    Lowered.Composed stripe =
        composed(
            "stripe",
            Map.of(
                new Position(0, 0, 0), scoped("stripe", STONE_ID),
                new Position(1, 0, 0), scoped("stripe", STONE_ID)));
    Lowered.Composed other =
        composed("other", Map.of(new Position(5, 0, 0), owned("other", DIRT_ID, Map.of())));
    var lowered = List.<Lowered>of(stripe, other);

    var designed =
        CellPlanner.planWithDesign(
            new CellPlanner.SiteInput(
                site(List.of(), lowered), lowered, Set.of(new Position(1, 0, 0))),
            new CellPlanner.Stored(AIR_ONLY, PlanData.supported()),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    assertEquals(
        List.of(held(write(0, 0, 0, 2, STONE_ID, "stripe")), write(5, 0, 0, 1, DIRT_ID, "other")),
        designed.design().get().runs());
  }

  @Test
  void anElementThatLosesACellHasNoRunThereAndTheWinnerHasOneRun() {
    Lowered.Composed road =
        composed(
            "road",
            Map.of(
                new Position(0, 0, 0), owned("road", STONE_ID, Map.of()),
                new Position(1, 0, 0), owned("road", STONE_ID, Map.of()),
                new Position(2, 0, 0), owned("road", STONE_ID, Map.of())));
    Lowered.Composed weeds =
        composed(
            "weeds",
            Map.of(
                new Position(1, 0, 0),
                    set("weeds", "earth", DIRT_ID, Lowered.Standing.YIELDING_EARTH),
                new Position(2, 0, 0),
                    set("weeds", "earth", DIRT_ID, Lowered.Standing.YIELDING_EARTH),
                new Position(3, 0, 0),
                    set("weeds", "earth", DIRT_ID, Lowered.Standing.YIELDING_EARTH)));

    DesignCells design = design(AIR_ONLY, List.of(weeds, road));

    assertEquals(
        List.of(write(0, 0, 0, 3, STONE_ID, "road"), write(3, 0, 0, 1, DIRT_ID, "weeds")),
        design.runs());
  }

  @Test
  void adjacentCellsOfTwoOwnersWithTheSameContentAreTwoRuns() {
    var left = element("left", STONE_ID, new Position(0, 0, 0), new Position(1, 0, 0));
    var right = element("right", STONE_ID, new Position(2, 0, 0), new Position(3, 0, 0));

    DesignCells design = design(AIR_ONLY, List.of(), right, left);

    assertEquals(
        List.of(write(0, 0, 0, 2, STONE_ID, "left"), write(2, 0, 0, 2, STONE_ID, "right")),
        design.runs());
  }

  @Test
  void runsAreInAscendingYThenZThenXWhateverTheOrderOfTheElements() {
    var high = element("high", STONE_ID, new Position(5, 1, 0), new Position(5, 1, 0));
    var south = element("south", STONE_ID, new Position(0, 0, 1), new Position(1, 0, 1));
    var north = element("north", STONE_ID, new Position(7, 0, 0), new Position(7, 0, 0));
    var west = element("west", STONE_ID, new Position(3, 0, 0), new Position(3, 0, 0));

    DesignCells design = design(AIR_ONLY, List.of(), high, south, north, west);

    assertEquals(
        List.of(
            write(3, 0, 0, 1, STONE_ID, "west"),
            write(7, 0, 0, 1, STONE_ID, "north"),
            write(0, 0, 1, 2, STONE_ID, "south"),
            write(5, 1, 0, 1, STONE_ID, "high")),
        design.runs());
  }

  @Test
  void theContentIsThePlannedOneWithThePropertiesAConnectionRulePredicts() {
    var rules =
        Map.of(
            "east",
                new Connection(
                    Registry.Direction.EAST, "true", "false", List.of(any(STONE_ID), any(FENCE))),
            "west",
                new Connection(
                    Registry.Direction.WEST, "true", "false", List.of(any(STONE_ID), any(FENCE))));
    var snapshot = holding(Map.of(new Position(0, 0, 0), STONE));
    var line = element("line", FENCE, new Position(1, 0, 0), new Position(2, 0, 0));
    var lowered = List.<Lowered>of();

    DesignCells design =
        designed(
                site(List.of(), lowered, line),
                snapshot,
                fenced(),
                Map.of(FENCE, unmasked(FENCE, rules)),
                lowered)
            .design()
            .get();

    // The first fence has stone to its west and the second fence to its east, the second has air
    // to its east.
    assertEquals(
        List.of(
            new DesignCells.Owned(
                1,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                FENCE,
                Map.of("east", "true", "west", "true"),
                "line",
                false,
                false),
            new DesignCells.Owned(
                2,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                FENCE,
                Map.of("east", "false", "west", "true"),
                "line",
                false,
                false)),
        design.runs());
  }

  @Test
  void aHeldElementsCellsCarryTheSamePredictedPropertiesAsAnyOthers() {
    var rules =
        Map.of(
            "east",
                new Connection(
                    Registry.Direction.EAST, "true", "false", List.of(any(STONE_ID), any(FENCE))),
            "west",
                new Connection(
                    Registry.Direction.WEST, "true", "false", List.of(any(STONE_ID), any(FENCE))));
    var snapshot = holding(Map.of(new Position(0, 0, 0), STONE));
    // The fence is held because it contends for x 2 with a stone, which conflicts with it there.
    var line = element("line", FENCE, new Position(1, 0, 0), new Position(2, 0, 0));
    var clash = element("clash", STONE_ID, new Position(2, 0, 0), new Position(2, 0, 0));
    var lowered = List.<Lowered>of();

    DesignCells design =
        designed(
                site(List.of(), lowered, line, clash),
                snapshot,
                fenced(),
                Map.of(FENCE, unmasked(FENCE, rules)),
                lowered)
            .design()
            .get();

    // Stone lies to the west of the fence, and the conflict beside it is no connection, whereas the
    // fence as set connects east and not west.
    assertEquals(
        List.of(
            new DesignCells.Owned(
                1,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                FENCE,
                Map.of("east", "false", "west", "true"),
                "line",
                true,
                false),
            new DesignCells.Conflict(2, 0, 0, 1, List.of("clash", "line"))),
        design.runs());
  }

  private static final String LAMP = "test:lamp";

  private static Family merging(String block, String... properties) {
    Family plain = family(block, Map.of());
    var writes =
        new Family.Writes(plain.defaultPayload(), plain.mask(), List.of(properties), List.of());

    return new Family(block, plain.origin(), plain.declared(), writes, plain.behavior());
  }

  @Test
  void overlaysOfAMergeableFamilyInOneCellAreOneRunWithTheMergedPropertiesOwnedByTheFirstByName() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    var states =
        new Registry.States(
            Map.of(
                "east", List.of("true", "false"),
                "north", List.of("true", "false"),
                "tint", List.of("red", "blue")),
            Map.of("east", "false", "north", "false", "tint", "red"));
    blocks.put(LAMP, new Registry.Family("test", states, RegistryFixtures.plain()));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
    var at = new Position(0, 0, 0);
    var beta = composed("beta", Map.of(at, lamp("beta", Map.of("east", "true"))));
    var alpha = composed("alpha", Map.of(at, lamp("alpha", Map.of("north", "true"))));
    var lowered = List.<Lowered>of(beta, alpha);

    DesignCells design =
        designed(
                site(List.of(), lowered),
                AIR_ONLY,
                registry,
                Map.of(LAMP, merging(LAMP, "north", "east")),
                lowered)
            .design()
            .get();

    // The `north` of one and the `east` of the other, and the one cell is alpha's alone.
    assertEquals(
        List.of(
            new DesignCells.Owned(
                0,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                LAMP,
                Map.of("east", "true", "north", "true", "tint", "red"),
                "alpha",
                false,
                false)),
        design.runs());
  }

  private static Lowered.SetCell lamp(String element, Map<String, String> state) {
    var role = new PlanCell.Role("fixture.shapes:overlay", "overlay", false);
    return new Lowered.SetCell(
        LAMP,
        state,
        Optional.of(new PlanCell.Owner(element, role)),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  @Test
  void aCellSetToCaveAirIsAWriteRunWithItsBlockAndNotAClear() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    var none = new Registry.States(Map.of(), Map.of());
    blocks.put("minecraft:cave_air", RegistryFixtures.family(none));
    var registry = new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
    var hollow =
        element("hollow", "minecraft:cave_air", new Position(0, 0, 0), new Position(0, 0, 0));
    var lowered = List.<Lowered>of();

    DesignCells design =
        designed(site(List.of(), lowered, hollow), AIR_ONLY, registry, Map.of(), lowered)
            .design()
            .get();

    assertEquals(
        List.of(
            new DesignCells.Owned(
                0,
                0,
                0,
                1,
                DesignCells.Role.WRITE,
                "minecraft:cave_air",
                Map.of(),
                "hollow",
                false,
                false)),
        design.runs());
  }

  @Test
  void theCellsThePlanWritesAreExactlyTheRunsThatAreNeitherHeldNorInPlaceNorConflicts() {
    var snapshot = holding(Map.of(new Position(1, 0, 0), STONE, new Position(6, 0, 0), DIRT));
    var floor = element("floor", STONE_ID, new Position(0, 0, 0), new Position(2, 0, 0));
    var rug = element("rug", DIRT_ID, new Position(5, 0, 0), new Position(7, 0, 0));
    var dig = element("dig", AIR, new Position(10, 0, 0), new Position(11, 0, 0));
    var ash = element("ash", STONE_ID, new Position(13, 0, 0), new Position(14, 0, 0));
    var elm = element("elm", DIRT_ID, new Position(14, 0, 0), new Position(15, 0, 0));

    CellPlanner.Designed designed =
        designedBy(snapshot, List.of(), List.of(), floor, rug, dig, ash, elm);

    var written = new TreeSet<Position>();
    for (WriteCell cell : designed.planned().cells()) {
      written.add(cell.at());
    }

    var fromRuns = new TreeSet<Position>();
    for (DesignCells.Run run : designed.design().get().runs()) {
      if (run instanceof DesignCells.Owned owned && !owned.held() && !owned.inPlace()) {
        for (long x = owned.x(); x < owned.x() + owned.length(); x++) {
          fromRuns.add(new Position(x, owned.y(), owned.z()));
        }
      }
    }

    assertEquals(written, fromRuns);
    assertEquals(false, written.isEmpty());
  }

  @Test
  void aSiteWithNoElementHasNoRuns() {
    assertEquals(List.of(), design(AIR_ONLY, List.of()).runs());
  }

  @Test
  void theDesignCellsAreAskedForAfterThePlanAndChangeNothingInIt() {
    var floor = element("floor", STONE_ID, new Position(0, 0, 0), new Position(1, 0, 0));
    var withDesign = designedBy(AIR_ONLY, List.of(), List.of(), floor);
    var plain =
        CellPlannerFixtures.plan(
            PlanData.site(floor), AIR_ONLY, PlanData.supported(), Map.of(), List.of());

    assertEquals(plain.cells(), withDesign.planned().cells());
    assertEquals(plain.findings(), withDesign.planned().findings());
    assertEquals(plain.confirms(), withDesign.planned().confirms());
    assertEquals(plain.conflicts(), withDesign.planned().conflicts());
    assertEquals(
        new ArrayList<>(plain.reports().keySet()),
        new ArrayList<>(withDesign.planned().reports().keySet()));
  }
}
