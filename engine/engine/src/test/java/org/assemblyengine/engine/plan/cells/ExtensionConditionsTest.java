package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.element;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the terminal-seam and captured-support conditions the plan evaluates once the elements are
/// composed.
class ExtensionConditionsTest {
  private static final String COMPONENT = "fixture.conditions";
  private static final String DIRT = "minecraft:dirt";
  private static final String UNLISTED = "test:unlisted";

  private static final StoredSnapshot FLOOR = SupportedFloor.snapshot();

  // The registry of `PlanData` with sturdy faces on the stone, on a slab sturdy only toward the
  // south and on a slab sturdy only toward the north, and none on the dirt.
  private static Registry registry() {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    var none = new Registry.States(Map.of(), Map.of());
    blocks.put("minecraft:stone", family(none, sturdy(List.of(Registry.Direction.values()))));
    blocks.put("test:south_slab", family(none, sturdy(List.of(Registry.Direction.SOUTH))));
    blocks.put("test:north_slab", family(none, sturdy(List.of(Registry.Direction.NORTH))));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  private static Registry.Family family(Registry.States states, Registry.Traits traits) {
    return new Registry.Family("test", states, traits);
  }

  private static Registry.Traits sturdy(List<Registry.Direction> faces) {
    var ordered = new ArrayList<>(faces);
    ordered.sort(null);

    return new Registry.Traits(
        false,
        List.of(),
        List.of(),
        List.of(new Registry.FaceRule(ordered, Map.of())),
        false,
        false);
  }

  // The plan of the extension elements and the `cells` elements, under the conditions.
  private static CellPlanner.Planned plan(
      Conditions conditions, List<Lowered> lowered, Site.Element... cells) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(cells),
            lowered.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered),
        new CellPlanner.Stored(FLOOR, registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(conditions, Rules.NONE, Reports.NONE));
  }

  private static Site.Extension extension(String name, String kind) {
    return extension(name, COMPONENT, kind);
  }

  private static Site.Extension extension(String name, String component, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 2, 7), component, kind, Map.of(), Map.of());
  }

  // A set cell of the block, owned by the element under the role `conditions:<role>`.
  private static Lowered.SetCell set(String element, String role, String block) {
    return set(element, role, "body", block, Lowered.Standing.STRUCTURE);
  }

  // A set cell of the block that holds the cell as strongly as the standing says, and whose role
  // is of the spatial class, which decides whether two elements overlay one another.
  private static Lowered.SetCell set(
      String element, String role, String spatialClass, String block, Lowered.Standing standing) {
    var owner =
        new PlanCell.Owner(element, new PlanCell.Role("conditions:" + role, spatialClass, false));

    return new Lowered.SetCell(block, Map.of(), Optional.of(owner), standing, Optional.empty());
  }

  private static SortedMap<Position, Lowered.SetCell> cells(Map<Position, Lowered.SetCell> cells) {
    var sorted = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    sorted.putAll(cells);

    return sorted;
  }

  private static SortedSet<Position> seams(Position... seams) {
    var sorted = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    sorted.addAll(List.of(seams));

    return sorted;
  }

  // An element of the kind with the cells and seam cells, none outside the bounds.
  private static Lowered.Composed composed(
      Site.Extension extension, Map<Position, Lowered.SetCell> cells, SortedSet<Position> seams) {
    return new Lowered.Composed(
        extension,
        cells(cells),
        false,
        seams,
        false,
        Lowered.GuardedFill.NONE,
        false,
        false,
        Lowered.Carrying.NONE);
  }

  // A port of the kind `port`, a block of dirt at the cell.
  private static Lowered.Composed port(String name, Position at) {
    return composed(extension(name, "port"), Map.of(at, set(name, "port", DIRT)), seams());
  }

  // A lane of dirt along z 5 from x 1 to x 4 at the height, whose seam cells are the given ones.
  private static Lowered.Composed lane(int y, Position... seams) {
    var cells = new LinkedHashMap<Position, Lowered.SetCell>();

    for (int x = 1; x <= 4; x++) {
      cells.put(new Position(x, y, 5), set("lane", "track", DIRT));
    }

    return composed(extension("lane", "lane"), cells, seams(seams));
  }

  // A lamp of the kind `lamp` with one cell of dirt under the role `conditions:<role>`.
  private static Lowered.Composed lamp(String role, Position at) {
    return composed(extension("lamp", "lamp"), Map.of(at, set("lamp", role, DIRT)), seams());
  }

  private static Conditions seam(List<String> kinds, List<String> blocks) {
    return new Conditions(List.of(laneSeam(kinds, blocks)), List.of());
  }

  private static Conditions.Seam laneSeam(List<String> kinds, List<String> blocks) {
    return new Conditions.Seam(COMPONENT, "lane", new TreeSet<>(kinds), new TreeSet<>(blocks));
  }

  private static Conditions.Support lampSupport(
      Registry.Direction side, List<String> blocks, boolean sturdy) {
    return new Conditions.Support(
        COMPONENT, "lamp", "conditions:lamp", side, new TreeSet<>(blocks), sturdy);
  }

  private static Conditions support(
      String kind, Registry.Direction side, List<String> blocks, boolean sturdy) {
    return new Conditions(
        List.of(),
        List.of(
            new Conditions.Support(
                COMPONENT, kind, "conditions:" + kind, side, new TreeSet<>(blocks), sturdy)));
  }

  // The causes and names of the findings of the code, in the order the plan gives.
  private static List<String> found(CellPlanner.Planned planned, Code code) {
    return planned.findings().stream()
        .map(finding -> assertInstanceOf(Finding.Named.class, finding))
        .filter(named -> named.code() == code)
        .map(named -> named.cause().text() + " " + named.name())
        .toList();
  }

  @Test
  void aSeamCellOwnedByAnElementOfAListedKindMeetsTheCondition() {
    // The ports of the kind `port` own the seam cells.
    var lowered =
        List.<Lowered>of(
            lane(1, new Position(0, 1, 5), new Position(5, 1, 5)),
            port("port_a", new Position(0, 1, 5)),
            port("port_b", new Position(5, 1, 5)));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of()), lowered);

    assertEquals(List.of(), planned.findings());
  }

  @Test
  void aSeamCellThatNoElementOwnsAndHoldsNoListedBlockIsOpenOnceHoweverManyAre() {
    // Both ends are open, and the element gets one finding at its place.
    var lowered = List.<Lowered>of(lane(1, new Position(0, 1, 5), new Position(5, 1, 5)));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of(DIRT)), lowered);

    assertEquals(List.of("open_seam lane"), found(planned, Code.PHYSICAL_SEAM));
    assertEquals(lowered.getFirst().element().place(), planned.findings().getFirst().place());

    // The lane keeps its four cells, and the lane's dirt is not the seam cells'.
    assertEquals(4, planned.cells().size());
  }

  @Test
  void aSeamCellHoldingAListedBlockMeetsTheConditionWhoeverOwnsIt() {
    // A `cells` element of dirt, which is not of a listed kind, sets the cell, and
    // dirt is a listed block.
    var lowered = List.<Lowered>of(lane(1, new Position(0, 1, 5), new Position(5, 1, 5)));
    var west = element("west", DIRT, new Position(0, 1, 5), new Position(0, 1, 5));
    var east = element("east", DIRT, new Position(5, 1, 5), new Position(5, 1, 5));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of(DIRT)), lowered, west, east);

    assertEquals(List.of(), found(planned, Code.PHYSICAL_SEAM));
  }

  @Test
  void aSeamCellTheSnapshotHoldsAListedBlockInMeetsTheCondition() {
    // The stone floor is the world where the plan writes no cell, and a lane on the
    // floor's row has its seam cells in it.
    var lowered = List.<Lowered>of(lane(0, new Position(0, 0, 5), new Position(5, 0, 5)));

    CellPlanner.Planned planned = plan(seam(List.of(), List.of("minecraft:stone")), lowered);

    assertEquals(List.of(), found(planned, Code.PHYSICAL_SEAM));
  }

  @Test
  void aCellsElementOwnsASeamCellOfTheKindCells() {
    // The kind of a `cells` element is `cells`.
    var lowered = List.<Lowered>of(lane(1, new Position(0, 1, 5), new Position(5, 1, 5)));
    var west = element("west", "minecraft:stone", new Position(0, 1, 5), new Position(0, 1, 5));
    var east = element("east", "minecraft:stone", new Position(5, 1, 5), new Position(5, 1, 5));

    assertEquals(
        List.of(),
        found(plan(seam(List.of("cells"), List.of()), lowered, west, east), Code.PHYSICAL_SEAM));
    assertEquals(
        List.of("open_seam lane"),
        found(plan(seam(List.of("port"), List.of()), lowered, west, east), Code.PHYSICAL_SEAM));
  }

  @Test
  void aSeamCellInPlaceStillBelongsToTheElementThatSetsIt() {
    // The ports set the stone the floor holds already, so they write nothing and get `AE5007`,
    // and a plan made again after an apply must still find the seams met.
    var west = Map.of(new Position(0, 0, 5), set("port_a", "port", "minecraft:stone"));
    var east = Map.of(new Position(5, 0, 5), set("port_b", "port", "minecraft:stone"));
    var lowered =
        List.<Lowered>of(
            lane(0, new Position(0, 0, 5), new Position(5, 0, 5)),
            PlanData.composed(extension("port_a", "port"), cells(west), false),
            PlanData.composed(extension("port_b", "port"), cells(east), false));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of()), lowered);

    assertEquals(List.of(), found(planned, Code.PHYSICAL_SEAM));
    assertEquals(
        List.of("nothing_written port_a", "nothing_written port_b"),
        found(planned, Code.PLAN_UNCHANGED));
    assertEquals(List.of(), found(planned, Code.PLAN_CELLS));
  }

  @Test
  void aSeamCellOutsideTheBoundsOrInAnUnreadChunkIsOpen() {
    // A seam cell outside the bounds is open whatever the condition lists, and so is
    // one in a chunk the snapshot does not cover, which nothing owns and which holds no block.
    var outside =
        new Lowered.Composed(
            extension("lane", "lane"),
            cells(Map.of(new Position(1, 1, 5), set("lane", "track", DIRT))),
            false,
            seams(),
            true,
            Lowered.GuardedFill.NONE,
            false,
            false,
            Lowered.Carrying.NONE);
    var unread =
        composed(
            extension("lane", "lane"),
            Map.of(new Position(15, 1, 5), set("lane", "track", DIRT)),
            seams(new Position(16, 1, 5)));
    Conditions listing = seam(List.of("lane"), List.of("minecraft:air"));

    assertEquals(
        List.of("open_seam lane"), found(plan(listing, List.of(outside)), Code.PHYSICAL_SEAM));
    assertEquals(
        List.of("open_seam lane"), found(plan(listing, List.of(unread)), Code.PHYSICAL_SEAM));
  }

  @Test
  void aConditionAppliesOnlyToTheKindOfTheComponentThatDeclaredIt() {
    // Another kind of the component, and the same kind of another component, are not
    // subject to the lane's condition.
    var otherKind =
        composed(
            extension("strip", "strip"),
            Map.of(new Position(1, 1, 5), set("strip", "track", DIRT)),
            seams(new Position(0, 1, 5)));
    var otherComponent =
        composed(
            extension("elsewhere", "fixture.other", "lane"),
            Map.of(new Position(1, 2, 5), set("elsewhere", "track", DIRT)),
            seams(new Position(0, 2, 5)));

    CellPlanner.Planned planned =
        plan(seam(List.of("port"), List.of()), List.of(otherKind, otherComponent));

    assertEquals(List.of(), found(planned, Code.PHYSICAL_SEAM));
  }

  @Test
  void anElementHeldOutOfThePlanGetsNoFindingOfACondition() {
    // The lane sets a block the registry dump does not list, so it has `AE5001` and
    // sets no cell, though its seam is open.
    var lane =
        composed(
            extension("lane", "lane"),
            Map.of(new Position(1, 1, 5), set("lane", "track", UNLISTED)),
            seams(new Position(0, 1, 5)));
    var lamp =
        composed(
            extension("lamp", "lamp"),
            Map.of(new Position(5, 1, 5), set("lamp", "lamp", UNLISTED)),
            seams());

    var seamed = plan(seam(List.of("port"), List.of()), List.of(lane));
    var leaning =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:air"), false),
            List.of(lamp));

    assertEquals(List.of(), found(seamed, Code.PHYSICAL_SEAM));
    assertEquals(List.of("unlisted_block lane"), found(seamed, Code.PLAN_CELLS));
    assertEquals(List.of(), found(leaning, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unlisted_block lamp"), found(leaning, Code.PLAN_CELLS));
  }

  @Test
  void aCellOfTheRoleWhoseNeighborHoldsAListedBlockMeetsTheCondition() {
    // The lamp at y 1 stands on the stone floor.
    var lamp = lamp("lamp", new Position(5, 1, 5));

    var met =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:stone"), false),
            List.of(lamp));
    var unmet = plan(support("lamp", Registry.Direction.DOWN, List.of(DIRT), false), List.of(lamp));

    assertEquals(List.of(), found(met, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unmet_support lamp"), found(unmet, Code.PHYSICAL_SUPPORT));
    assertEquals(lamp.element().place(), unmet.findings().getFirst().place());

    // The lamp keeps its cell.
    assertEquals(1, unmet.cells().size());
  }

  @Test
  void aNeighborOwnedByTheSameElementMeetsTheConditionAndEachElementGetsOneFinding() {
    // The upper cell of the post leans on its lower cell, which the
    // element owns, and the lower cells on the floor. With the floor not listed those two cells
    // are unmet, and the one finding is the element's.
    var post =
        composed(
            extension("post", "lamp"),
            Map.of(
                new Position(5, 1, 5), set("post", "lamp", DIRT),
                new Position(5, 2, 5), set("post", "lamp", DIRT),
                new Position(7, 1, 5), set("post", "lamp", DIRT)),
            seams());

    var met =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:stone"), false),
            List.of(post));
    var unmet =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:air"), false),
            List.of(post));

    assertEquals(List.of(), found(met, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unmet_support post"), found(unmet, Code.PHYSICAL_SUPPORT));
  }

  @Test
  void onlyTheCellsOfTheConditionsRoleAreTested() {
    // The element's cell of another role stands on a block no condition lists.
    var element = lamp("base", new Position(5, 1, 5));

    CellPlanner.Planned planned =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:air"), false),
            List.of(element));

    assertEquals(List.of(), found(planned, Code.PHYSICAL_SUPPORT));
  }

  @Test
  void aSturdyNeighborMeetsTheConditionByTheFaceTowardTheCell() {
    // The hook leans north, so its neighbor's face toward it is the
    // south face.
    var hook =
        composed(
            extension("hook", "hook"),
            Map.of(new Position(5, 1, 5), set("hook", "hook", DIRT)),
            seams());
    var south = element("slab", "test:south_slab", new Position(5, 1, 4), new Position(5, 1, 4));
    var north = element("slab", "test:north_slab", new Position(5, 1, 4), new Position(5, 1, 4));
    var dirt = element("slab", DIRT, new Position(5, 1, 4), new Position(5, 1, 4));
    var stone = element("slab", "minecraft:stone", new Position(5, 1, 4), new Position(5, 1, 4));

    var sturdy = support("hook", Registry.Direction.NORTH, List.of(), true);
    var either = support("hook", Registry.Direction.NORTH, List.of(DIRT), true);
    var block = support("hook", Registry.Direction.NORTH, List.of(DIRT), false);

    assertEquals(List.of(), found(plan(sturdy, List.of(hook), south), Code.PHYSICAL_SUPPORT));
    assertEquals(List.of(), found(plan(sturdy, List.of(hook), stone), Code.PHYSICAL_SUPPORT));
    assertEquals(
        List.of("unmet_support hook"),
        found(plan(sturdy, List.of(hook), north), Code.PHYSICAL_SUPPORT));
    assertEquals(
        List.of("unmet_support hook"),
        found(plan(sturdy, List.of(hook), dirt), Code.PHYSICAL_SUPPORT));

    // A listed block meets a condition that is also sturdy, and a sturdy face meets it too, but a
    // sturdy face does not meet a condition that is not.
    assertEquals(List.of(), found(plan(either, List.of(hook), dirt), Code.PHYSICAL_SUPPORT));
    assertEquals(List.of(), found(plan(either, List.of(hook), south), Code.PHYSICAL_SUPPORT));
    assertEquals(
        List.of("unmet_support hook"),
        found(plan(block, List.of(hook), south), Code.PHYSICAL_SUPPORT));
  }

  @Test
  void aNeighborNothingOwnsAndTheSnapshotDoesNotHoldIsNeverMet() {
    // The rim at the last column leans east on a cell outside the snapshot.
    var rim =
        composed(
            extension("rim", "rim"),
            Map.of(new Position(15, 1, 5), set("rim", "rim", DIRT)),
            seams());

    CellPlanner.Planned planned =
        plan(support("rim", Registry.Direction.EAST, List.of("minecraft:air"), true), List.of(rim));

    assertEquals(List.of("unmet_support rim"), found(planned, Code.PHYSICAL_SUPPORT));
  }

  @Test
  void aConditionReportsAMarginOfOneExactlyWhenThereIsOne() {
    assertEquals(OptionalInt.empty(), PlanData.margin(Conditions.NONE));
    assertEquals(OptionalInt.of(1), PlanData.margin(seam(List.of("port"), List.of())));
    assertEquals(
        OptionalInt.of(1),
        PlanData.margin(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:stone"), false)));
  }

  @Test
  void anElementMustMeetEverySeamConditionOfItsKindWhateverTheirOrder() {
    // The port owns the seam cell and the cell holds dirt, so the kind and the dirt
    // meet their conditions, and the stone does not. The unmet one is first and then last.
    var lowered =
        List.<Lowered>of(lane(1, new Position(0, 1, 5)), port("port_a", new Position(0, 1, 5)));
    Conditions.Seam byKind = laneSeam(List.of("port"), List.of());
    Conditions.Seam byDirt = laneSeam(List.of(), List.of(DIRT));
    Conditions.Seam byStone = laneSeam(List.of(), List.of("minecraft:stone"));

    var met = plan(new Conditions(List.of(byKind, byDirt), List.of()), lowered);
    var stoneLast = plan(new Conditions(List.of(byKind, byStone), List.of()), lowered);
    var stoneFirst = plan(new Conditions(List.of(byStone, byKind), List.of()), lowered);

    assertEquals(List.of(), found(met, Code.PHYSICAL_SEAM));
    assertEquals(List.of("open_seam lane"), found(stoneLast, Code.PHYSICAL_SEAM));
    assertEquals(List.of("open_seam lane"), found(stoneFirst, Code.PHYSICAL_SEAM));
  }

  @Test
  void anElementMustMeetEverySupportConditionOfItsKindWhateverTheirOrder() {
    // The lamp stands on stone and has air above it, and no dirt below.
    var lowered = List.<Lowered>of(lamp("lamp", new Position(5, 1, 5)));
    var stone = lampSupport(Registry.Direction.DOWN, List.of("minecraft:stone"), false);
    var air = lampSupport(Registry.Direction.UP, List.of("minecraft:air"), false);
    var dirt = lampSupport(Registry.Direction.DOWN, List.of(DIRT), false);

    var met = plan(new Conditions(List.of(), List.of(stone, air)), lowered);
    var dirtLast = plan(new Conditions(List.of(), List.of(stone, dirt)), lowered);
    var dirtFirst = plan(new Conditions(List.of(), List.of(dirt, stone)), lowered);

    assertEquals(List.of(), found(met, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unmet_support lamp"), found(dirtLast, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unmet_support lamp"), found(dirtFirst, Code.PHYSICAL_SUPPORT));
  }

  // An element of the kind that sets the cells under the role and class, none of them a seam.
  private static Lowered.Composed holder(
      String name, String kind, Map<Position, Lowered.SetCell> cells) {
    return composed(extension(name, kind), cells, seams());
  }

  @Test
  void aSeamCellTwoElementsSetBelongsToTheOneThatWinsIt() {
    // The port holds the cell as a structure and the filler as air, so the port wins
    // it. The filler sets the cell and does not own it.
    Position at = new Position(0, 1, 5);
    var lowered =
        List.<Lowered>of(
            lane(1, at),
            port("port_a", at),
            holder(
                "filler",
                "filler",
                Map.of(
                    at, set("filler", "filler", "body", "minecraft:air", Lowered.Standing.AIR))));

    var port = plan(seam(List.of("port"), List.of()), lowered);
    var filler = plan(seam(List.of("filler"), List.of()), lowered);

    assertEquals(List.of(), found(port, Code.PHYSICAL_SEAM));
    assertEquals(List.of("open_seam lane"), found(filler, Code.PHYSICAL_SEAM));
  }

  @Test
  void aSeamCellWhoseContendersConflictHasNoOwner() {
    // Two ports set the cell to different blocks as structures, so neither wins it.
    Position at = new Position(0, 1, 5);
    var lowered =
        List.<Lowered>of(
            lane(1, at),
            port("port_a", at),
            holder("port_b", "port", Map.of(at, set("port_b", "port", "minecraft:stone"))));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of()), lowered);

    assertEquals(List.of("open_seam lane"), found(planned, Code.PHYSICAL_SEAM));
    assertEquals(List.of("structure port_a", "structure port_b"), found(planned, Code.CONFLICT));
  }

  @Test
  void aSeamCellHasNoOwnerWhenItsSourceIsHeldOut() {
    // The port wins the cell, but it also sets a block the registry dump does not
    // list, so it is held out and the cell has no owner.
    Position at = new Position(0, 1, 5);
    Map<Position, Lowered.SetCell> cells =
        Map.of(
            at,
            set("port_a", "port", DIRT),
            new Position(3, 1, 8),
            set("port_a", "port", UNLISTED));
    var lowered =
        List.<Lowered>of(
            lane(1, at),
            holder("port_a", "port", cells),
            holder(
                "filler",
                "filler",
                Map.of(
                    at, set("filler", "filler", "body", "minecraft:air", Lowered.Standing.AIR))));

    CellPlanner.Planned planned = plan(seam(List.of("port"), List.of()), lowered);

    assertEquals(List.of("unlisted_block port_a"), found(planned, Code.PLAN_CELLS));
    assertEquals(List.of("open_seam lane"), found(planned, Code.PHYSICAL_SEAM));
  }

  @Test
  void aSeamCellHasNoOwnerWhenACoOwnerIsHeldOut() {
    // The port overlays the wall's surface and wins the cell with the wall as a
    // co-owner. With the wall in the plan the seam is met, and with the wall held out, because it
    // also sets a block the registry dump does not list, the cell has no owner.
    Position at = new Position(0, 1, 5);
    var overlay = set("port_a", "port", "overlay", DIRT, Lowered.Standing.STRUCTURE);
    var surface = set("wall", "wall", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE);
    var broken = set("wall", "wall", "surface", UNLISTED, Lowered.Standing.STRUCTURE);
    var wall = holder("wall", "wall", Map.of(at, surface));
    var heldWall = holder("wall", "wall", Map.of(at, surface, new Position(3, 1, 8), broken));
    var port = holder("port_a", "port", Map.of(at, overlay));

    var met = plan(seam(List.of("port"), List.of()), List.of(lane(1, at), port, wall));
    var open = plan(seam(List.of("port"), List.of()), List.of(lane(1, at), port, heldWall));

    assertEquals(List.of(), found(met, Code.PHYSICAL_SEAM));
    assertEquals(List.of("unlisted_block wall"), found(open, Code.PLAN_CELLS));
    assertEquals(List.of("open_seam lane"), found(open, Code.PHYSICAL_SEAM));
  }

  @Test
  void aCellTheElementLostToAnotherIsNotACellOfItsRole() {
    // The lamp's cell is also set by a rival that holds it more
    // strongly, so the rival owns it and the lamp has no cell of the role to test. Without the
    // rival the cell stands on stone, which the condition does not list.
    Position at = new Position(5, 1, 5);
    var lamp =
        holder(
            "lamp",
            "lamp",
            Map.of(at, set("lamp", "lamp", "body", "minecraft:air", Lowered.Standing.AIR)));
    var rival = holder("rival", "rival", Map.of(at, set("rival", "rival", DIRT)));
    Conditions air = support("lamp", Registry.Direction.DOWN, List.of("minecraft:air"), false);

    var lost = plan(air, List.of(lamp, rival));
    var kept = plan(air, List.of(lamp));

    assertEquals(List.of(), found(lost, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of("unmet_support lamp"), found(kept, Code.PHYSICAL_SUPPORT));
  }

  @Test
  void aNeighborTheElementLostToAnotherIsNotItsOwn() {
    // The post's upper cell leans on its lower cell, which a rival sets
    // to a block and holds more strongly. The rival owns the neighbor, so it meets the condition
    // only by what it holds.
    Position lower = new Position(5, 1, 5);
    var post =
        holder(
            "post",
            "lamp",
            Map.of(
                lower,
                set("post", "base", "body", "minecraft:air", Lowered.Standing.AIR),
                new Position(5, 2, 5),
                set("post", "lamp", DIRT)));
    var rival = holder("rival", "rival", Map.of(lower, set("rival", "rival", DIRT)));

    var unlisted =
        plan(
            support("lamp", Registry.Direction.DOWN, List.of("minecraft:air"), false),
            List.of(post, rival));
    var listed =
        plan(support("lamp", Registry.Direction.DOWN, List.of(DIRT), false), List.of(post, rival));

    assertEquals(List.of("unmet_support post"), found(unlisted, Code.PHYSICAL_SUPPORT));
    assertEquals(List.of(), found(listed, Code.PHYSICAL_SUPPORT));
  }

  @Test
  void whichElementIsBlamedDoesNotDependOnTheOrderOfTheElements() {
    // Two lanes with open seams, given in either order.
    var first = lane(1, new Position(0, 1, 5));
    var second =
        composed(
            extension("band", "lane"),
            Map.of(new Position(1, 1, 8), set("band", "track", DIRT)),
            seams(new Position(0, 1, 8)));

    var forward = plan(seam(List.of("port"), List.of()), List.of(first, second));
    var backward = plan(seam(List.of("port"), List.of()), List.of(second, first));

    assertEquals(List.of("open_seam band", "open_seam lane"), found(forward, Code.PHYSICAL_SEAM));
    assertEquals(found(forward, Code.PHYSICAL_SEAM), found(backward, Code.PHYSICAL_SEAM));
  }
}
