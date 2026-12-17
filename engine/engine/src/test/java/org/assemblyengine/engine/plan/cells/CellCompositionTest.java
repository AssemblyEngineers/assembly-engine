package org.assemblyengine.engine.plan.cells;

import static org.assemblyengine.engine.plan.PlanData.AIR;
import static org.assemblyengine.engine.plan.PlanData.DIRT;
import static org.assemblyengine.engine.plan.PlanData.GRASS;
import static org.assemblyengine.engine.plan.PlanData.STONE;
import static org.assemblyengine.engine.plan.PlanData.element;
import static org.assemblyengine.engine.plan.PlanData.write;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.UNOWNED_AIR;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.cells;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.composed;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.described;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.extension;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.family;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owned;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.owner;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.plan;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.set;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.stoneAt;
import static org.assemblyengine.engine.plan.cells.CellPlannerFixtures.write;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.ConflictCell;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.registry.Family;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins composition of extension claims and competing cell parts.
class CellCompositionTest {
  private static final StoredSnapshot AIR_ONLY = PlanData.airChunk();

  // A family of the block whose `merge` is the properties, which makes its overlays mergeable.
  private static Family merging(String block, String... properties) {
    Family plain = family(block, Map.of());
    var writes =
        new Family.Writes(plain.defaultPayload(), plain.mask(), List.of(properties), List.of());

    return new Family(block, plain.origin(), plain.declared(), writes, plain.behavior());
  }

  // A set cell owned by the element under a scoped role of the class given.
  private static Lowered.SetCell scoped(String element, String spatialClass, String block) {
    return new Lowered.SetCell(
        block,
        Map.of(),
        Optional.of(
            new PlanCell.Owner(
                element, new PlanCell.Role("fixture.shapes:" + spatialClass, spatialClass, true))),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  // The plan of extension elements alone, when the ownership index holds the active claim of
  // another scoped role at the cells `claimed`.
  private static CellPlanner.Planned claimedExtensions(
      Set<Position> claimed, List<Lowered> lowered) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            lowered.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, lowered, claimed),
        new CellPlanner.Stored(AIR_ONLY, PlanData.supported()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));
  }

  @Test
  void anOverlayOnASurfaceConflictsWhenBothPartsAreUnderScopedRoles() {
    Lowered.Composed road =
        composed(
            "road", Map.of(new Position(0, 0, 0), scoped("road", "surface", "minecraft:stone")));
    Lowered.Composed paint =
        composed(
            "paint", Map.of(new Position(0, 0, 0), scoped("paint", "overlay", "minecraft:dirt")));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(road, paint));

    // The overlay's element and the surface's co-owner would each hold a scoped
    // claim on the cell, so it is a conflict.
    assertEquals(List.of("AE3004 structure paint", "AE3004 structure road"), described(planned));
    assertEquals(
        List.of(new ConflictCell(new Position(0, 0, 0), List.of("paint", "road"))),
        planned.conflicts());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anOverlayOnASurfaceStillSharesTheCellWhenOnlyOneOfTheTwoPartsIsScoped() {
    // At x 0 a scoped surface and an unscoped overlay, at x 1 the reverse.
    Lowered.Composed road =
        composed(
            "road",
            Map.of(
                new Position(0, 0, 0), scoped("road", "surface", "minecraft:stone"),
                new Position(1, 0, 0),
                    set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed paint =
        composed(
            "paint",
            Map.of(
                new Position(0, 0, 0),
                    set("paint", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE),
                new Position(1, 0, 0), scoped("paint", "overlay", "minecraft:dirt")));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(road, paint));

    assertEquals(List.of(), described(planned));
    assertEquals(
        List.of(List.of("road"), List.of("road")),
        planned.cells().stream().map(WriteCell::coOwners).toList());
  }

  @Test
  void anOverlayThatIsScopedNeverTakesACellFromAnotherOverlay() {
    Lowered.Composed one =
        composed("one", Map.of(new Position(0, 0, 0), scoped("one", "overlay", "minecraft:dirt")));
    Lowered.Composed two =
        composed(
            "two",
            Map.of(
                new Position(0, 0, 0),
                set("two", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE)));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(one, two));

    // The overlays of two elements conflict, though their content is the same.
    assertEquals(List.of("AE3004 structure one", "AE3004 structure two"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anExtensionElementWithAScopedClaimOnAnotherClaimGetsClaimedAndNoCells() {
    Lowered.Composed stripe =
        composed(
            "stripe",
            Map.of(
                new Position(0, 0, 0), scoped("stripe", "surface", "minecraft:stone"),
                new Position(1, 0, 0), scoped("stripe", "surface", "minecraft:stone")));
    Lowered.Composed gate =
        composed(
            "gate",
            Map.of(
                new Position(2, 0, 0), scoped("gate", "surface", "minecraft:stone"),
                new Position(3, 0, 0), scoped("gate", "surface", "minecraft:stone")));
    Lowered.Composed other =
        composed(
            "other", Map.of(new Position(5, 0, 0), owned("other", "minecraft:dirt", Map.of())));

    CellPlanner.Planned planned =
        claimedExtensions(
            Set.of(new Position(1, 0, 0), new Position(2, 0, 0)), List.of(stripe, gate, other));

    // One claimed cell takes every cell of an element, so stripe and gate each get
    // the finding once, and the other element is still planned.
    assertEquals(List.of("AE5001 claimed gate", "AE5001 claimed stripe"), described(planned));
    assertEquals(
        List.of(new Position(5, 0, 0)), planned.cells().stream().map(WriteCell::at).toList());
  }

  @Test
  void anExtensionElementWithAnotherFindingDoesNotAlsoGetClaimed() {
    Lowered.Composed glass =
        composed(
            "glass", Map.of(new Position(0, 0, 0), scoped("glass", "surface", "minecraft:glass")));

    CellPlanner.Planned planned = claimedExtensions(Set.of(new Position(0, 0, 0)), List.of(glass));

    assertEquals(List.of("AE5001 unlisted_block glass"), described(planned));
  }

  @Test
  void aRefusedExtensionElementGetsTheLoweringFindingAndSetsNoCell() {
    var refused = new Lowered.Unresolved(extension("gate"), Cause.REFUSED);

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(refused));

    assertEquals(List.of("AE3003 refused gate"), described(planned));
    assertEquals(refused.element().place(), planned.findings().getFirst().place());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anUnresolvedElementGetsOneLoweringFindingForEachCauseAndNoOther() {
    var causes = new TreeSet<Cause>(List.of(Cause.NO_GROUND, Cause.UNKNOWN_ANCHOR));
    var unresolved = new Lowered.Unresolved(extension("gate"), causes);
    Lowered.Composed post =
        composed("post", Map.of(new Position(0, 0, 0), owned("post", "minecraft:stone", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(unresolved, post));

    // `gate` sets no cell, gets no finding
    // of `AE5001`, and `post` is still planned.
    assertEquals(
        List.of("AE3003 no_ground gate", "AE3003 unknown_anchor gate"), described(planned));
    assertEquals(
        List.of(
            new WriteCell(
                new Position(0, 0, 0),
                AIR,
                STONE,
                owned("post", "minecraft:stone", Map.of()).owner(),
                List.of())),
        planned.cells());
  }

  @Test
  void anExtensionElementThatSetsAStructurePartInACellsElementsBoxConflictsWithIt() {
    var floor = element("floor", "minecraft:stone", new Position(0, 0, 0), new Position(3, 0, 0));
    var near = element("near", "minecraft:stone", new Position(5, 0, 0), new Position(5, 0, 0));
    Lowered.Composed gate =
        composed("gate", Map.of(new Position(2, 0, 0), owned("gate", "minecraft:dirt", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(gate), floor, near);

    // `near` touches neither and is still planned.
    assertEquals(List.of("AE3004 structure floor", "AE3004 structure gate"), described(planned));
    assertEquals(List.of(write(new Position(5, 0, 0), AIR, STONE, "near")), planned.cells());
    assertEquals(
        List.of(new ConflictCell(new Position(2, 0, 0), List.of("floor", "gate"))),
        planned.conflicts());
  }

  @Test
  void anExtensionElementOfALowerStandingInACellsElementsBoxLosesItSilently() {
    var floor = element("floor", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));
    Lowered.Composed hill =
        composed(
            "hill",
            Map.of(
                new Position(1, 0, 0),
                set("hill", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE),
                new Position(2, 0, 0),
                set("hill", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE)));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(hill), floor);

    // The floor's block counts as a structure part.
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), AIR, STONE, "floor"),
            write(new Position(1, 0, 0), AIR, STONE, "floor"),
            write(new Position(2, 0, 0), AIR, DIRT, "hill", "envelope")),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void twoExtensionElementsThatSetAStructurePartInOneCellConflict() {
    Lowered.Composed left =
        composed(
            "left",
            Map.of(
                new Position(0, 0, 0), owned("left", "minecraft:dirt", Map.of()),
                new Position(1, 0, 0), owned("left", "minecraft:dirt", Map.of())));
    Lowered.Composed right =
        composed(
            "right", Map.of(new Position(1, 0, 0), owned("right", "minecraft:dirt", Map.of())));
    Lowered.Composed apart =
        composed(
            "apart", Map.of(new Position(5, 0, 0), owned("apart", "minecraft:dirt", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(apart, left, right));

    // `left` writes not even the cell it alone sets.
    assertEquals(List.of("AE3004 structure left", "AE3004 structure right"), described(planned));
    assertEquals(
        List.of(new Position(5, 0, 0)), planned.cells().stream().map(WriteCell::at).toList());
    assertEquals(
        List.of(new ConflictCell(new Position(1, 0, 0), List.of("left", "right"))),
        planned.conflicts());
  }

  @Test
  void aLowerStandingLosesACellWhicheverElementSortsFirst() {
    // At each cell `a` sorts first and has the lower standing, so `b` takes the cell: yielding
    // earth below air, air below firm earth, firm earth below an envelope, an envelope below a
    // structure part.
    var snapshot = stoneAt(0, 4);
    Lowered.Composed a =
        composed(
            "a",
            Map.of(
                new Position(0, 0, 0),
                set("a", "earth", "minecraft:dirt", Lowered.Standing.YIELDING_EARTH),
                new Position(1, 0, 0),
                UNOWNED_AIR,
                new Position(2, 0, 0),
                set("a", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH),
                new Position(3, 0, 0),
                set("a", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE)));
    Lowered.Composed b =
        composed(
            "b",
            Map.of(
                new Position(0, 0, 0),
                UNOWNED_AIR,
                new Position(1, 0, 0),
                set("b", "earth", "minecraft:grass_block", Lowered.Standing.FIRM_EARTH),
                new Position(2, 0, 0),
                set("b", "envelope", "minecraft:air", Lowered.Standing.ENVELOPE),
                new Position(3, 0, 0),
                set("b", "body", "minecraft:grass_block", Lowered.Standing.STRUCTURE)));

    CellPlanner.Planned planned = plan(snapshot, List.of(), List.of(a, b));

    // `a` loses each cell, gets no finding and owns
    // nothing, and is not unchanged since none of its cells holds what `b` sets.
    assertEquals(
        List.of(
            new WriteCell(new Position(0, 0, 0), STONE, AIR, Optional.empty(), List.of()),
            write(new Position(1, 0, 0), STONE, GRASS, "b", "earth"),
            write(new Position(2, 0, 0), STONE, AIR, "b", "envelope"),
            write(new Position(3, 0, 0), STONE, GRASS, "b", "body")),
        cells(planned));
    assertEquals(List.of(), described(planned));
  }

  @Test
  void anElementThatLosesEveryCellItSetsToContentInPlaceWritesNothing() {
    // The stone at (0, 0, 0) is in place for `wall`, which takes the cell from `hill`.
    var snapshot = stoneAt(0, 1);
    Lowered.Composed hill =
        composed(
            "hill",
            Map.of(
                new Position(0, 0, 0),
                set("hill", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH)));
    Lowered.Composed wall =
        composed("wall", Map.of(new Position(0, 0, 0), owned("wall", "minecraft:stone", Map.of())));

    CellPlanner.Planned planned = plan(snapshot, List.of(), List.of(hill, wall));

    assertEquals(
        List.of("AE5007 nothing_written hill", "AE5007 nothing_written wall"), described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void airAndYieldingEarthContendersGiveTheCellToTheFirstByName() {
    var snapshot = stoneAt(0, 2);
    // At x 0 the unowned air of each, and at x 1 two yielding earths of different blocks.
    Lowered.Composed a =
        composed(
            "a",
            Map.of(
                new Position(0, 0, 0),
                UNOWNED_AIR,
                new Position(1, 0, 0),
                set("a", "earth", "minecraft:dirt", Lowered.Standing.YIELDING_EARTH)));
    Lowered.Composed b =
        composed(
            "b",
            Map.of(
                new Position(0, 0, 0),
                UNOWNED_AIR,
                new Position(1, 0, 0),
                set("b", "earth", "minecraft:grass_block", Lowered.Standing.YIELDING_EARTH)));

    // `b` comes first, so a planner that took the first element listed would give it each cell.
    CellPlanner.Planned planned = plan(snapshot, List.of(), List.of(b, a));

    // The cell has `a`'s content and owner, and air has none.
    assertEquals(
        List.of(
            new WriteCell(new Position(0, 0, 0), STONE, AIR, Optional.empty(), List.of()),
            write(new Position(1, 0, 0), STONE, DIRT, "a", "earth")),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void envelopeAndFirmEarthContendersShareACellOfOneContentAndConflictOverTwo() {
    var snapshot = stoneAt(0, 4);
    // Envelopes at x 0 and x 1, firm earths at x 2 and x 3; the same content at x 0 and x 2.
    Lowered.Composed tunnel =
        composed(
            "tunnel",
            Map.of(
                new Position(0, 0, 0),
                set("tunnel", "envelope", "minecraft:air", Lowered.Standing.ENVELOPE),
                new Position(2, 0, 0),
                set("tunnel", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH)));
    Lowered.Composed shaft =
        composed(
            "shaft",
            Map.of(
                new Position(0, 0, 0),
                set("shaft", "envelope", "minecraft:air", Lowered.Standing.ENVELOPE),
                new Position(2, 0, 0),
                set("shaft", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH)));
    Lowered.Composed cut =
        composed(
            "cut",
            Map.of(
                new Position(1, 0, 0),
                set("cut", "envelope", "minecraft:air", Lowered.Standing.ENVELOPE),
                new Position(3, 0, 0),
                set("cut", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH)));
    Lowered.Composed bank =
        composed(
            "bank",
            Map.of(
                new Position(1, 0, 0),
                set("bank", "envelope", "minecraft:dirt", Lowered.Standing.ENVELOPE)));
    Lowered.Composed mound =
        composed(
            "mound",
            Map.of(
                new Position(3, 0, 0),
                set("mound", "earth", "minecraft:grass_block", Lowered.Standing.FIRM_EARTH)));

    CellPlanner.Planned shared = plan(snapshot, List.of(), List.of(tunnel, shaft));
    CellPlanner.Planned apart = plan(snapshot, List.of(), List.of(cut, bank, mound));

    // `shaft` sorts first, so the cell has its owner.
    assertEquals(
        List.of(
            write(new Position(0, 0, 0), STONE, AIR, "shaft", "envelope"),
            write(new Position(2, 0, 0), STONE, DIRT, "shaft", "earth")),
        cells(shared));

    // `cut` contends in both conflicts and gets each cause once.
    assertEquals(
        List.of(
            "AE3004 envelope bank",
            "AE3004 earth cut",
            "AE3004 envelope cut",
            "AE3004 earth mound"),
        described(apart));
    assertEquals(List.of(), apart.cells());
    assertEquals(
        List.of(
            new ConflictCell(new Position(1, 0, 0), List.of("bank", "cut")),
            new ConflictCell(new Position(3, 0, 0), List.of("cut", "mound"))),
        apart.conflicts());
  }

  @Test
  void aNonAirOverlayOnAnotherElementsSurfaceTakesTheCellAndTheSurfacesElementCoOwnsIt() {
    // `arrow` sorts before `road` and `zebra` after it, so the overlay takes the cell whichever
    // contender is first by name.
    Lowered.Composed road =
        composed(
            "road",
            Map.of(
                new Position(0, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE),
                new Position(1, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE),
                new Position(2, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed arrow =
        composed(
            "arrow",
            Map.of(
                new Position(0, 0, 0),
                set("arrow", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE)));
    Lowered.Composed zebra =
        composed(
            "zebra",
            Map.of(
                new Position(1, 0, 0),
                set("zebra", "overlay", "minecraft:grass_block", Lowered.Standing.STRUCTURE)));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(zebra, road, arrow));

    // The cell has the overlay's content and owner, and `co_owners`
    // names the surface's element. A cell `road` alone sets has none.
    assertEquals(
        List.of(
            new WriteCell(
                new Position(0, 0, 0),
                AIR,
                DIRT,
                Optional.of(owner("arrow", "overlay")),
                List.of("road")),
            new WriteCell(
                new Position(1, 0, 0),
                AIR,
                GRASS,
                Optional.of(owner("zebra", "overlay")),
                List.of("road")),
            write(new Position(2, 0, 0), AIR, STONE, "road", "surface")),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  // A block with two boolean properties a family may merge and a colour it may not, in the
  // registry of `PlanData.supported()`.
  private static final String LAMP = "test:lamp";

  // A second block of the same properties and values, whose family merges the same two, so only
  // the block tells its overlays from the lamp's.
  private static final String LAMP2 = "test:lamp2";

  private static Registry withLamp() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    var states =
        new Registry.States(
            Map.of(
                "east", List.of("true", "false"),
                "north", List.of("true", "false"),
                "tint", List.of("red", "blue")),
            Map.of("east", "false", "north", "false", "tint", "red"));

    blocks.put(LAMP, new Registry.Family("test", states, RegistryFixtures.plain()));
    blocks.put(LAMP2, new Registry.Family("test", states, RegistryFixtures.plain()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  // The lamp in the state given, as the element sets the cell under a role of the class given.
  private static Lowered.SetCell lamp(
      String element, String spatialClass, Map<String, String> state) {
    return new Lowered.SetCell(
        LAMP,
        state,
        Optional.of(owner(element, spatialClass)),
        Lowered.Standing.STRUCTURE,
        Optional.empty());
  }

  private static Content lampState(String north, String east, String tint) {
    return new Content.Plain(LAMP, Map.of("east", east, "north", north, "tint", tint));
  }

  // The plan of extension elements when the lamp's family merges its `north` and `east`.
  private static CellPlanner.Planned planLamps(Lowered.Composed... lowered) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            Arrays.stream(lowered).map(Lowered::element).toList(),
            List.of(),
            List.of());

    return plan(
        site,
        AIR_ONLY,
        withLamp(),
        Map.of(LAMP, merging(LAMP, "north", "east"), LAMP2, merging(LAMP2, "north", "east")),
        List.of(lowered));
  }

  @Test
  void overlaysOfAMergeableBlockMergeIntoOneCellOwnedByTheFirstByName() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed beta =
        composed("beta", Map.of(at, lamp("beta", "overlay", Map.of("east", "true"))));
    Lowered.Composed alpha =
        composed("alpha", Map.of(at, lamp("alpha", "overlay", Map.of("north", "true"))));

    CellPlanner.Planned planned = planLamps(beta, alpha);

    // `north` from one and `east` from the other, the property
    // outside the merge at its one value, the first by name the owner and the other the co-owner.
    assertEquals(
        List.of(
            new WriteCell(
                at,
                AIR,
                lampState("true", "true", "red"),
                Optional.of(owner("alpha", "overlay")),
                List.of("beta"))),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void theMergeDoesNotDependOnTheOrderOfTheElements() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed one =
        composed("one", Map.of(at, lamp("one", "overlay", Map.of("east", "true"))));
    Lowered.Composed two =
        composed("two", Map.of(at, lamp("two", "overlay", Map.of("north", "true"))));

    // An OR and sorted co-owners, so either order gives one plan.
    assertEquals(planLamps(one, two), planLamps(two, one));
  }

  @Test
  void severalMergedOverlaysAreCoOwnersInCodePointOrder() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed carol = composed("carol", Map.of(at, lamp("carol", "overlay", Map.of())));
    Lowered.Composed alice =
        composed("alice", Map.of(at, lamp("alice", "overlay", Map.of("east", "true"))));
    Lowered.Composed bob =
        composed("bob", Map.of(at, lamp("bob", "overlay", Map.of("north", "true"))));
    Lowered.Composed adam = composed("Adam", Map.of(at, lamp("Adam", "overlay", Map.of())));

    CellPlanner.Planned planned = planLamps(carol, alice, bob, adam);

    // The owner is the first in code point order, so `Adam` before
    // `alice`, and the rest follow in that order whatever the order they were lowered in.
    assertEquals(
        List.of(
            new WriteCell(
                at,
                AIR,
                lampState("true", "true", "red"),
                Optional.of(owner("Adam", "overlay")),
                List.of("alice", "bob", "carol"))),
        cells(planned));
  }

  @Test
  void aSurfaceBeneathMergedOverlaysIsOneMoreCoOwner() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed road =
        composed(
            "amid",
            Map.of(at, set("amid", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed paint =
        composed("paint", Map.of(at, lamp("paint", "overlay", Map.of("north", "true"))));
    Lowered.Composed dot =
        composed("dot", Map.of(at, lamp("dot", "overlay", Map.of("east", "true"))));

    CellPlanner.Planned planned = planLamps(road, paint, dot);

    // The merged overlay counts as one overlay on the surface, owned by `dot`, with
    // the other overlay and the surface as its co-owners in code point order. The surface keeps
    // nothing of the cell.
    assertEquals(
        List.of(
            new WriteCell(
                at,
                AIR,
                lampState("true", "true", "red"),
                Optional.of(owner("dot", "overlay")),
                List.of("amid", "paint"))),
        cells(planned));
    assertEquals(List.of(), planned.conflicts());
  }

  @Test
  void overlaysThatDoNotMergeConflict() {
    // At x 0 a property outside the merge differs, at x 1 a role is scoped, at x 2 the blocks
    // differ, at x 3 the block's family declares no merge, and at x 4 a body shares the cell.
    Lowered.Composed one =
        composed(
            "one",
            Map.of(
                new Position(0, 0, 0), lamp("one", "overlay", Map.of("tint", "blue")),
                new Position(1, 0, 0), lamp("one", "overlay", Map.of()),
                new Position(2, 0, 0), lamp("one", "overlay", Map.of()),
                new Position(3, 0, 0),
                    set("one", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE),
                new Position(4, 0, 0), lamp("one", "overlay", Map.of())));
    Lowered.Composed two =
        composed(
            "two",
            Map.of(
                new Position(0, 0, 0), lamp("two", "overlay", Map.of()),
                new Position(1, 0, 0), scoped("two", "overlay", LAMP),
                new Position(2, 0, 0),
                    set("two", "overlay", "minecraft:grass_block", Lowered.Standing.STRUCTURE),
                new Position(3, 0, 0),
                    set("two", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE),
                new Position(4, 0, 0), lamp("two", "overlay", Map.of())));
    Lowered.Composed wall =
        composed("wall", Map.of(new Position(4, 0, 0), lamp("wall", "body", Map.of())));

    CellPlanner.Planned planned = planLamps(one, two, wall);

    // Each cell conflicts as it did before merging
    // existed, and every contender of each gets `AE3004`.
    assertEquals(
        List.of(
            new ConflictCell(new Position(0, 0, 0), List.of("one", "two")),
            new ConflictCell(new Position(1, 0, 0), List.of("one", "two")),
            new ConflictCell(new Position(2, 0, 0), List.of("one", "two")),
            new ConflictCell(new Position(3, 0, 0), List.of("one", "two")),
            new ConflictCell(new Position(4, 0, 0), List.of("one", "two", "wall"))),
        planned.conflicts());
  }

  @Test
  void aSurfaceUnderScopedMergeableOverlaysStillConflicts() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed road =
        composed(
            "road",
            Map.of(at, set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed one = composed("one", Map.of(at, scoped("one", "overlay", LAMP)));
    Lowered.Composed two = composed("two", Map.of(at, lamp("two", "overlay", Map.of())));

    CellPlanner.Planned planned = planLamps(road, one, two);

    // One overlay is under a scoped role, so the overlays do not merge and three
    // contenders conflict.
    assertEquals(List.of(new ConflictCell(at, List.of("one", "road", "two"))), planned.conflicts());
  }

  @Test
  void overlaysOfTwoBlocksThatAgreeOnEveryOtherPropertyConflict() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed one =
        composed("one", Map.of(at, lamp("one", "overlay", Map.of("north", "true"))));
    Lowered.Composed two =
        composed(
            "two",
            Map.of(
                at,
                new Lowered.SetCell(
                    LAMP2,
                    Map.of("east", "true"),
                    Optional.of(owner("two", "overlay")),
                    Lowered.Standing.STRUCTURE,
                    Optional.empty())));

    CellPlanner.Planned planned = planLamps(one, two);

    // Both families merge `north` and `east`, and the blocks have the same
    // properties and the same `tint`, so only "they set the cell to one block" keeps the two lamps
    // from merging into one lamp that `two` co-owns without having set it.
    assertEquals(List.of(new ConflictCell(at, List.of("one", "two"))), planned.conflicts());
    assertEquals(List.of(), planned.cells().stream().filter(c -> c.at().equals(at)).toList());
  }

  @Test
  void overlaysThatWouldMergeConflictWhenASurfaceIsNotTheOneOtherContender() {
    Position at = new Position(0, 0, 0);
    Lowered.Composed dab =
        composed("dab", Map.of(at, lamp("dab", "overlay", Map.of("north", "true"))));
    Lowered.Composed dib =
        composed("dib", Map.of(at, lamp("dib", "overlay", Map.of("east", "true"))));
    Lowered.Composed amid =
        composed(
            "amid",
            Map.of(at, set("amid", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed road =
        composed(
            "road",
            Map.of(at, set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed zed = composed("zed", Map.of(at, owned("zed", "minecraft:stone", Map.of())));

    // The surface must be the one other contender, so a second surface, or a body
    // after the surface, makes every contender conflict and none loses the cell silently.
    assertEquals(
        List.of(new ConflictCell(at, List.of("amid", "dab", "dib", "road"))),
        planLamps(dab, dib, amid, road).conflicts());
    assertEquals(
        List.of(new ConflictCell(at, List.of("amid", "dab", "dib", "zed"))),
        planLamps(dab, dib, amid, zed).conflicts());
  }

  @Test
  void anOverlayThatIsAirOrNotAloneOnASurfaceConflictsWithIt() {
    // At x 0 an overlay of air on a surface, at x 1 two overlays on a surface, at x 2 an overlay on
    // a body, and at x 3 two surfaces. A clear of `loose`, of a lower standing, sets x 3 too.
    Lowered.Composed road =
        composed(
            "road",
            Map.of(
                new Position(0, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE),
                new Position(1, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE),
                new Position(3, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed hole =
        composed(
            "hole",
            Map.of(
                new Position(0, 0, 0),
                set("hole", "overlay", "minecraft:air", Lowered.Standing.STRUCTURE)));
    Lowered.Composed one =
        composed(
            "one",
            Map.of(
                new Position(1, 0, 0),
                set("one", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE)));
    Lowered.Composed two =
        composed(
            "two",
            Map.of(
                new Position(1, 0, 0),
                set("two", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE),
                new Position(2, 0, 0),
                set("two", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE)));
    Lowered.Composed wall =
        composed("wall", Map.of(new Position(2, 0, 0), owned("wall", "minecraft:stone", Map.of())));
    Lowered.Composed lane =
        composed(
            "lane",
            Map.of(
                new Position(3, 0, 0),
                set("lane", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE)));
    Lowered.Composed loose =
        composed(
            "loose",
            Map.of(
                new Position(3, 0, 0),
                new Lowered.SetCell(
                    "minecraft:air",
                    Map.of(),
                    Optional.empty(),
                    Lowered.Standing.AIR,
                    Optional.empty()),
                new Position(5, 0, 0),
                set("loose", "earth", "minecraft:dirt", Lowered.Standing.FIRM_EARTH)));

    CellPlanner.Planned planned =
        plan(AIR_ONLY, List.of(), List.of(road, hole, one, two, wall, lane, loose));

    // `loose` loses x 3
    // silently, is no contender there, and still writes the cell it alone sets.
    assertEquals(
        List.of(
            "AE3004 structure hole",
            "AE3004 structure lane",
            "AE3004 structure one",
            "AE3004 structure road",
            "AE3004 structure two",
            "AE3004 structure wall"),
        described(planned));
    assertEquals(
        List.of(
            new ConflictCell(new Position(0, 0, 0), List.of("hole", "road")),
            new ConflictCell(new Position(1, 0, 0), List.of("one", "road", "two")),
            new ConflictCell(new Position(2, 0, 0), List.of("two", "wall")),
            new ConflictCell(new Position(3, 0, 0), List.of("lane", "road"))),
        planned.conflicts());
    assertEquals(
        List.of(write(new Position(5, 0, 0), AIR, DIRT, "loose", "earth")), planned.cells());
  }

  @Test
  void conflictCellsAreFromTheBottomUpWithTheirContendersInCodePointOrder() {
    // `Zed` sorts before `alpha` by code point, though not alphabetically, and is listed second.
    Lowered.Composed alpha =
        composed(
            "alpha",
            Map.of(
                new Position(4, 1, 0), owned("alpha", "minecraft:dirt", Map.of()),
                new Position(9, 0, 2), owned("alpha", "minecraft:dirt", Map.of())));
    Lowered.Composed zed =
        composed(
            "Zed",
            Map.of(
                new Position(4, 1, 0), owned("Zed", "minecraft:stone", Map.of()),
                new Position(9, 0, 2), owned("Zed", "minecraft:stone", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(alpha, zed));

    assertEquals(
        List.of(
            new ConflictCell(new Position(9, 0, 2), List.of("Zed", "alpha")),
            new ConflictCell(new Position(4, 1, 0), List.of("Zed", "alpha"))),
        planned.conflicts());
  }

  @Test
  void aCellWhoseCoOwnerHasAFindingIsNotWrittenAndItsSourceHasNone() {
    // `road` sets a glass the registry lacks at x 1, so it has a finding.
    Lowered.Composed road =
        composed(
            "road",
            Map.of(
                new Position(0, 0, 0),
                set("road", "surface", "minecraft:stone", Lowered.Standing.STRUCTURE),
                new Position(1, 0, 0),
                set("road", "surface", "minecraft:glass", Lowered.Standing.STRUCTURE)));
    Lowered.Composed arrow =
        composed(
            "arrow",
            Map.of(
                new Position(0, 0, 0),
                set("arrow", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE),
                new Position(3, 0, 0),
                set("arrow", "overlay", "minecraft:dirt", Lowered.Standing.STRUCTURE)));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(arrow, road));

    // The cell `arrow` alone sets is still written.
    assertEquals(List.of("AE5001 unlisted_block road"), described(planned));
    assertEquals(
        List.of(write(new Position(3, 0, 0), AIR, DIRT, "arrow", "overlay")), planned.cells());
  }

  @Test
  void aCellSetByThreeBoxesIsAConflictThatNamesEachContenderOnce() {
    // Every pair of the three boxes meets at (1, 0, 0), so the cell is found three times.
    var a = element("a", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));
    var b = element("b", "minecraft:stone", new Position(1, 0, 0), new Position(2, 0, 0));
    var c = element("c", "minecraft:stone", new Position(1, 0, 0), new Position(1, 0, 1));

    CellPlanner.Planned planned = plan(AIR_ONLY, a, b, c);

    // The contenders are strictly ascending.
    assertEquals(
        List.of("AE3004 structure a", "AE3004 structure b", "AE3004 structure c"),
        described(planned));
    assertEquals(
        List.of(new ConflictCell(new Position(1, 0, 0), List.of("a", "b", "c"))),
        planned.conflicts());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aCellSetByTwoBoxesAndAnExtensionElementIsAConflictThatNamesEachContenderOnce() {
    // The extension element's cell is in both boxes, which meet there as well.
    var a = element("a", "minecraft:stone", new Position(0, 0, 0), new Position(1, 0, 0));
    var b = element("b", "minecraft:stone", new Position(1, 0, 0), new Position(2, 0, 0));
    Lowered.Composed gate =
        composed("gate", Map.of(new Position(1, 0, 0), owned("gate", "minecraft:dirt", Map.of())));

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(gate), a, b);

    assertEquals(
        List.of("AE3004 structure a", "AE3004 structure b", "AE3004 structure gate"),
        described(planned));
    assertEquals(
        List.of(new ConflictCell(new Position(1, 0, 0), List.of("a", "b", "gate"))),
        planned.conflicts());
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void anExtensionElementGetsEachCauseOnceInCauseOrderWhicheverCellsHoldIt() {
    var snapshot =
        PlanData.snapshot(0, 0, 2, 1, List.of(PlanData.air(0, 0, 16), PlanData.unsafe(1, 0)));
    var protection = new Box(new Position(0, 0, 0), new Position(0, 0, 1));
    Lowered.Composed many =
        composed(
            "many",
            Map.of(
                new Position(0, 0, 0), owned("many", "minecraft:glass", Map.of()),
                new Position(0, 0, 1), owned("many", "minecraft:glass", Map.of()),
                new Position(16, 0, 0), owned("many", "minecraft:chest", Map.of()),
                new Position(17, 0, 0), owned("many", "minecraft:chest", Map.of()),
                new Position(2, 0, 0), owned("many", "minecraft:lever", Map.of("face", "side")),
                new Position(3, 0, 0), owned("many", "minecraft:lever", Map.of("colour", "red"))));

    CellPlanner.Planned planned = plan(snapshot, List.of(protection), List.of(many));

    // A value no property has and a
    // property the block has not are both an invalid state, and either gives the cause once.
    assertEquals(
        List.of(
            "AE5001 block_entity many",
            "AE5001 invalid_state many",
            "AE5001 protected many",
            "AE5001 unknown_content many",
            "AE5001 unlisted_block many"),
        described(planned));
    assertEquals(List.of(), planned.cells());
  }

  @Test
  void aPropertyTheBlockHasNotIsAnInvalidStateOnItsOwn() {
    Lowered.Composed odd =
        composed(
            "odd",
            Map.of(
                new Position(0, 0, 0), owned("odd", "minecraft:lever", Map.of("colour", "red"))));

    assertEquals(
        List.of("AE5001 invalid_state odd"), described(plan(AIR_ONLY, List.of(), List.of(odd))));
  }

  @Test
  void aCellOnlyTouchingAProtectionIsNotProtected() {
    var protection = new Box(new Position(0, 0, 0), new Position(0, 0, 0));
    Lowered.Composed beside =
        composed(
            "beside", Map.of(new Position(1, 0, 0), owned("beside", "minecraft:dirt", Map.of())));

    assertEquals(List.of(), described(plan(AIR_ONLY, List.of(protection), List.of(beside))));
  }

  @Test
  void anExtensionElementOutsideTheBoundsGetsOnlyThatCauseAndItsCellsInsideStillConflict() {
    var floor = element("floor", "minecraft:stone", new Position(0, 0, 0), new Position(0, 0, 0));
    // Its one cell inside the bounds is a glass the registry lacks, in the floor's box.
    var wide =
        composed(
            "wide",
            Map.of(new Position(0, 0, 0), owned("wide", "minecraft:glass", Map.of())),
            true);

    CellPlanner.Planned planned = plan(AIR_ONLY, List.of(), List.of(wide), floor);

    // `AE3004` is not `AE5001`, so `wide` gets both.
    assertEquals(
        List.of("AE3004 structure floor", "AE3004 structure wide", "AE5001 outside_bounds wide"),
        described(planned));
    assertEquals(List.of(), planned.cells());
    assertEquals(
        List.of(new ConflictCell(new Position(0, 0, 0), List.of("floor", "wide"))),
        planned.conflicts());
  }
}
