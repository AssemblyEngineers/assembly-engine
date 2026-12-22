package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.BARS;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.any;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.fenced;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.holding;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.predicted;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Connection;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.junit.jupiter.api.Test;

/// The blocks a design sets whose sides or shape follow their neighbors in a way that no family
/// describes, which the plan must name instead of guessing.
class UndescribedCellPlannerTest {
  private static final String STAIRS = "minecraft:oak_stairs";
  private static final Position FIRST = new Position(1, 1, 1);
  private static final Position SECOND = new Position(3, 1, 1);
  private static final Position THIRD = new Position(5, 1, 1);
  private static final Map<String, String> FOUR =
      Map.of("north", "false", "south", "false", "west", "false", "east", "false");

  @Test
  void aBlockWithSidesNoFamilyDescribesIsNamedAtItsElementAndItsCellsAreStillPlanned() {
    var planned = plan(Map.of(), element("bars", BARS, Map.of()));

    assertEquals(List.of(finding("bars", BARS)), undescribed(planned));
    assertEquals(1, planned.cells().size());
  }

  @Test
  void aBlockWhoseSidesTheElementWritesHasNoFinding() {
    var missingOne = new TreeMap<>(FOUR);
    missingOne.remove("west");

    assertEquals(List.of(), undescribed(plan(Map.of(), element("bars", BARS, FOUR))));
    assertEquals(
        List.of(finding("bars", BARS)),
        undescribed(plan(Map.of(), element("bars", BARS, missingOne))));
  }

  @Test
  void aBlockWithTwoSidesFollowsNoNeighbor() {
    var planned = plan(Map.of(), element("fence", CellPlannerFixtures.FENCE, Map.of()));

    assertEquals(List.of(), undescribed(planned));
  }

  @Test
  void aBlockIsDescribedByARuleForEachSideOrByListingItUnderMerge() {
    var rules = new LinkedHashMap<String, Connection>();
    for (Registry.Direction direction :
        List.of(
            Registry.Direction.NORTH,
            Registry.Direction.SOUTH,
            Registry.Direction.WEST,
            Registry.Direction.EAST)) {
      rules.put(
          CellPlannerFixtures.side(direction),
          new Connection(direction, "true", "false", List.of(any(BARS))));
    }
    var three = new LinkedHashMap<>(rules);
    three.remove("east");
    Family merged =
        family(
            BARS,
            new Family.Writes(
                Optional.empty(),
                new Mask(List.of(), List.of(), List.of()),
                List.of("east", "north", "south", "west"),
                List.of()),
            new Family.Behavior(new TreeMap<>(), Optional.empty(), Optional.empty(), false));

    Site.Element bars = element("bars", BARS, Map.of());

    assertEquals(List.of(), undescribed(plan(Map.of(BARS, family(BARS, rules)), bars)));
    assertEquals(List.of(), undescribed(plan(Map.of(BARS, merged), bars)));
    assertEquals(
        List.of(finding("bars", BARS)), undescribed(plan(Map.of(BARS, family(BARS, three)), bars)));
  }

  @Test
  void anElementOfAnExtensionHasOneFindingForEachBlockInTheOrderOfTheIds() {
    var cells = new LinkedHashMap<Position, Lowered.SetCell>();
    cells.put(FIRST, owned("deck", STAIRS, Map.of()));
    cells.put(SECOND, owned("deck", BARS, Map.of()));
    cells.put(THIRD, owned("deck", BARS, Map.of()));

    var planned = plan(Map.of(), List.of(composed("deck", cells)));

    assertEquals(List.of(BARS, STAIRS), names(planned));
    assertEquals(3, planned.cells().size());
  }

  @Test
  void aStateALowererWritesIsItsWord() {
    var cells = Map.of(FIRST, owned("deck", STAIRS, Map.of("shape", "straight")));

    assertEquals(List.of(), undescribed(plan(Map.of(), List.of(composed("deck", cells)))));
  }

  @Test
  void anUnlistedBlockAndAStateItDoesNotTakeHaveOnlyTheirOwnFinding() {
    var planned =
        plan(
            Map.of(),
            element("odd", "minecraft:marble", Map.of()),
            element("bars", BARS, Map.of("north", "up")));

    assertEquals(List.of(), undescribed(planned));
  }

  @Test
  void aSnapshotBlockThatNoElementSetsIsNotNamed() {
    Map<Position, Content> held = Map.of(SECOND, new Content.Plain(BARS, FOUR));

    var planned =
        predicted(
            registry(),
            Map.of(),
            holding(held),
            List.of(),
            element("stone", "minecraft:stone", Map.of()));

    assertEquals(List.of(), undescribed(planned));
  }

  private static CellPlanner.Planned plan(Map<String, Family> families, Site.Element... elements) {
    return predicted(registry(), families, PlanData.airChunk(), List.of(), elements);
  }

  private static CellPlanner.Planned plan(Map<String, Family> families, List<Lowered> lowered) {
    return predicted(registry(), families, PlanData.airChunk(), lowered);
  }

  private static Site.Element element(String name, String block, Map<String, String> state) {
    return new Site.Element(
        name,
        new Place.Position(name + ".ae", 1, 7),
        new Box(FIRST, FIRST),
        block,
        false,
        new TreeMap<>(state));
  }

  private static Finding finding(String element, String block) {
    return new Finding.Named(
        Code.PLAN_UNDESCRIBED,
        Cause.UNDESCRIBED_STATE,
        new Place.Position(element + ".ae", 1, 7),
        block);
  }

  private static List<Finding> undescribed(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .filter(finding -> finding.code() == Code.PLAN_UNDESCRIBED)
        .toList();
  }

  private static List<String> names(CellPlanner.Planned planned) {
    return undescribed(planned).stream().map(finding -> ((Finding.Named) finding).name()).toList();
  }

  private static Registry registry() {
    var blocks = new LinkedHashMap<>(fenced().blocks());
    blocks.put(
        STAIRS,
        RegistryFixtures.family(
            new Registry.States(
                Map.of("shape", List.of("straight", "outer_left")), Map.of("shape", "straight"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }
}
