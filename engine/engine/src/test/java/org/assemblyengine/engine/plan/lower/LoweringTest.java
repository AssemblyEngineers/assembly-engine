package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins how an extension element's forms compose into the cells it sets, and how the element its
/// lowerer reads gives its members. [ResolvingTest] pins the anchors, the geometry of the forms and
/// the dependencies, and [ReadingTest] the reads.
class LoweringTest {
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY = role("shapes:body", SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role EDGE = role("shapes:edge", SpatialClass.EDGE, Scope.UNSCOPED);
  private static final Role GROUND = role("shapes:ground", SpatialClass.EARTH, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(7, 7, 7));

  private static Role role(String name, SpatialClass spatialClass, Scope scope) {
    return new Role(new RoleName(name), spatialClass, scope);
  }

  // An extension element of `slab`, with the members given.
  private static Site.Extension extension(String name, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, "slab", members, Map.of());
  }

  // The kind `slab`, with the members and the lowerer, of a component that registered `BODY`,
  // `EDGE` and `GROUND`.
  private static Registration slab(List<Member> members, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    for (Role role : List.of(BODY, EDGE, GROUND)) {
      roles.put(role.name().text(), role);
    }

    return new Registration(
        "slab", COMPONENT, members, List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  // What the forms compose to, for one element named `slab` in the bounds.
  private static Lowered.Composed composed(Form... forms) {
    var site = site(extension("slab", Map.of()));

    List<Lowered> lowered = lower(site, List.of(slab(List.of(), _ -> Arrays.asList(forms))));

    return assertInstanceOf(Lowered.Composed.class, lowered.getFirst());
  }

  // Lowers the site against a stored snapshot of air and the small registry dump.
  private static List<Lowered> lower(Site site, List<Registration> registrations) {
    return TestLowering.lower(site, registrations, PlanData.airChunk(), PlanData.registry());
  }

  private static Site site(Site.Extension... extensions) {
    return new Site(
        "minecraft:overworld", BOUNDS, List.of(), List.of(extensions), List.of(), List.of());
  }

  private static Box box(long x0, long x1) {
    return new Box(new Position(x0, 0, 0), new Position(x1, 0, 0));
  }

  private static Form solid(long x0, long x1, Role role, String tag, BlockState content) {
    Part part =
        role.spatialClass() == SpatialClass.EARTH
            ? Part.earth(role, tag, content, Firmness.FIRM)
            : Part.of(role, tag, content);

    return new Form.Solid(box(x0, x1), part);
  }

  private static Optional<PlanCell.Owner> owner(Role role) {
    return Optional.of(
        new PlanCell.Owner(
            "slab",
            new PlanCell.Role(
                role.name().text(), role.spatialClass().text(), role.scope() == Scope.SCOPED)));
  }

  // The block of the cell at x on the bottom row.
  private static String block(Lowered.Composed composed, long x) {
    return composed.cells().get(new Position(x, 0, 0)).block();
  }

  @Test
  void eachFormContributesToTheCellsItCoversAndTheElementSetsExactlyThose() {
    var cells =
        new Form.Cells(
            Map.of(
                new Position(5, 0, 0), Part.of(BODY, "a", DIRT),
                new Position(4, 0, 0), Part.of(BODY, "a", DIRT)));

    Lowered.Composed composed =
        composed(solid(0, 1, BODY, "a", STONE), new Form.Clear(box(2, 2)), cells);

    // In bottom-up order.
    assertEquals(
        List.of(
            new Position(0, 0, 0),
            new Position(1, 0, 0),
            new Position(2, 0, 0),
            new Position(4, 0, 0),
            new Position(5, 0, 0)),
        List.copyOf(composed.cells().keySet()));
    assertEquals(
        new Lowered.SetCell(
            "minecraft:stone", Map.of(), owner(BODY), Lowered.Standing.STRUCTURE, Optional.empty()),
        composed.cells().get(new Position(0, 0, 0)));
    // A clear sets air that no element owns.
    assertEquals(
        new Lowered.SetCell(
            "minecraft:air", Map.of(), Optional.empty(), Lowered.Standing.AIR, Optional.empty()),
        composed.cells().get(new Position(2, 0, 0)));
    assertEquals("minecraft:dirt", block(composed, 5));
    assertEquals(false, composed.outside());
  }

  @Test
  void aPartOutranksAClearWhicheverComesFirst() {
    Lowered.Composed composed =
        composed(
            solid(0, 0, BODY, "a", STONE),
            solid(1, 1, GROUND, "a", DIRT),
            new Form.Clear(box(0, 1)));

    // The clear comes last and still loses, at x 1 to an earth part, the lowest
    // class.
    assertEquals("minecraft:stone", block(composed, 0));
    assertEquals("minecraft:dirt", block(composed, 1));
  }

  @Test
  void aLaterClassOutranksAnEarlierOneWhateverTheTagsAndOrder() {
    Lowered.Composed composed =
        composed(solid(0, 0, EDGE, "a", STONE), solid(0, 0, BODY, "z", DIRT));

    // The class is ranked before the tag and the index.
    assertEquals("minecraft:stone", block(composed, 0));
    assertEquals(owner(EDGE), composed.cells().get(new Position(0, 0, 0)).owner());
  }

  @Test
  void ofOneClassTheLaterTagInCodePointOrderOutranksTheOther() {
    // "Z" is before "a" in code point order, and after it in a case-blind or locale order.
    Lowered.Composed composed =
        composed(
            solid(0, 0, BODY, "b", STONE),
            solid(0, 0, BODY, "a", DIRT),
            solid(1, 1, BODY, "a", STONE),
            solid(1, 1, BODY, "Z", DIRT));

    // The tag ranks equal classes, in code point order.
    assertEquals("minecraft:stone", block(composed, 0));
    assertEquals("minecraft:stone", block(composed, 1));
  }

  @Test
  void contributionsNoOtherRuleRanksAreRankedByTheIndexOfTheirForm() {
    Lowered.Composed composed =
        composed(
            solid(0, 1, BODY, "a", STONE),
            solid(0, 0, BODY, "a", DIRT),
            new Form.Clear(box(2, 2)),
            new Form.Clear(box(2, 2)));

    // The last emitted wins.
    assertEquals("minecraft:dirt", block(composed, 0));
    assertEquals("minecraft:stone", block(composed, 1));
    assertEquals("minecraft:air", block(composed, 2));
  }

  @Test
  void anEarthPartOfAirSetsACellNoElementOwnsAndAnyOtherPartOwnsItsCell() {
    var state = new BlockState("minecraft:lever", Map.of("face", "floor"));
    Lowered.Composed composed =
        composed(
            solid(0, 0, GROUND, "a", AIR),
            solid(1, 1, GROUND, "a", STONE),
            solid(2, 2, BODY, "a", AIR),
            solid(3, 3, BODY, "a", state));

    assertEquals(Optional.empty(), composed.cells().get(new Position(0, 0, 0)).owner());
    assertEquals(owner(GROUND), composed.cells().get(new Position(1, 0, 0)).owner());
    assertEquals(owner(BODY), composed.cells().get(new Position(2, 0, 0)).owner());
    assertEquals(
        new Lowered.SetCell(
            "minecraft:lever",
            Map.of("face", "floor"),
            owner(BODY),
            Lowered.Standing.STRUCTURE,
            Optional.empty()),
        composed.cells().get(new Position(3, 0, 0)));
  }

  @Test
  void eachSetCellHasTheStandingOfThePartOrClearThatSetsIt() {
    var envelope = role("shapes:envelope", SpatialClass.ENVELOPE, Scope.UNSCOPED);
    var surface = role("shapes:surface", SpatialClass.SURFACE, Scope.UNSCOPED);
    var site = site(extension("slab", Map.of()));
    var registration =
        new Registration(
            "slab",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ ->
                List.of(
                    new Form.Solid(box(0, 0), Part.earth(GROUND, "a", DIRT, Firmness.YIELDING)),
                    new Form.Solid(box(1, 1), Part.earth(GROUND, "a", AIR, Firmness.FIRM)),
                    new Form.Solid(box(2, 2), Part.earth(GROUND, "a", DIRT, Firmness.FIRM)),
                    new Form.Solid(box(3, 3), Part.of(envelope, "a", AIR)),
                    new Form.Solid(box(4, 4), Part.of(surface, "a", STONE)),
                    new Form.Clear(box(5, 5)))),
            new TreeMap<>(
                Map.of(
                    GROUND.name().text(),
                    GROUND,
                    envelope.name().text(),
                    envelope,
                    surface.name().text(),
                    surface)));

    var composed =
        assertInstanceOf(Lowered.Composed.class, lower(site, List.of(registration)).getFirst());

    // The standings across elements: earth of air
    // stands with a clear whatever its firmness, and an envelope of air is still an envelope.
    var standings = new ArrayList<Lowered.Standing>();
    for (long x = 0; x <= 5; x++) {
      standings.add(composed.cells().get(new Position(x, 0, 0)).standing());
    }

    assertEquals(
        List.of(
            Lowered.Standing.YIELDING_EARTH,
            Lowered.Standing.AIR,
            Lowered.Standing.FIRM_EARTH,
            Lowered.Standing.ENVELOPE,
            Lowered.Standing.STRUCTURE,
            Lowered.Standing.AIR),
        standings);
  }

  @Test
  void aFormReachingPastTheBoundsMarksTheElementOutsideAndOnlyItsCellsInsideAreKept() {
    var huge = new Box(new Position(Long.MIN_VALUE, 0, 0), new Position(Long.MAX_VALUE, 0, 0));

    Lowered.Composed composed = composed(new Form.Solid(huge, Part.of(BODY, "a", STONE)));

    // A box as large as a `Box` holds is cut to the bounds.
    assertTrue(composed.outside());
    assertEquals(8, composed.cells().size());

    Lowered.Composed beyond =
        composed(new Form.Cells(Map.of(new Position(8, 0, 0), Part.of(BODY, "a", STONE))));

    assertTrue(beyond.outside());
    assertEquals(Map.of(), beyond.cells());
  }

  // Lowers one element `slab` whose lowerer gives the forms, and asserts that it has no cell and
  // the one cause given.
  private static void assertCause(Cause cause, Form... forms) {
    var site = site(extension("slab", Map.of()));

    List<Lowered> lowered = lower(site, List.of(slab(List.of(), _ -> Arrays.asList(forms))));

    assertEquals(List.of(new Lowered.Unresolved(site.extensions().getFirst(), cause)), lowered);
  }

  @Test
  void theEarliestFormThatBreaksARuleGivesTheCause() {
    var foreign = solid(0, 0, role("shapes:frame", SpatialClass.BODY, Scope.UNSCOPED), "a", STONE);
    Form mark = new Form.Mark(new Name("top"), new Anchor.At(new Position(0, 0, 0)));

    assertCause(Cause.DUPLICATE_MARK, mark, mark, foreign);
    assertCause(Cause.FOREIGN_ROLE, foreign, mark, mark);
  }

  @Test
  void aPartWhoseRoleTheComponentDidNotRegisterIsAForeignRole() {
    var renamed = role("shapes:frame", SpatialClass.BODY, Scope.UNSCOPED);
    var reclassed = role("shapes:body", SpatialClass.EDGE, Scope.UNSCOPED);
    var scoped = role("shapes:body", SpatialClass.BODY, Scope.SCOPED);

    // Equal in name, class and scope.
    for (Role role : List.of(renamed, reclassed, scoped)) {
      assertCause(Cause.FOREIGN_ROLE, solid(0, 0, role, "a", STONE));
      assertCause(
          Cause.FOREIGN_ROLE,
          new Form.Cells(Map.of(new Position(0, 0, 0), Part.of(role, "a", STONE))));
      assertCause(
          Cause.FOREIGN_ROLE,
          new Form.Stamp(
              new Anchor.At(new Position(0, 0, 0)),
              0,
              Map.of(new Position(0, 0, 0), Part.of(role, "a", STONE))));
      assertCause(
          Cause.FOREIGN_ROLE, new Form.Columns(box(0, 0), Part.of(role, "a", STONE), List.of()));
      assertCause(
          Cause.FOREIGN_ROLE,
          sweep(List.of(new Section(0, 0, Part.of(role, "a", STONE))), List.of()));
    }
  }

  // A sweep of a straight path along the bottom row.
  private static Form sweep(List<Section> profile, List<Slot> slots) {
    return new Form.Sweep(
        List.of(new Anchor.At(new Position(0, 0, 0)), new Anchor.At(new Position(3, 0, 0))),
        profile,
        slots);
  }

  @Test
  void aFormThatBreaksMoreThanOneRuleGivesForeignRoleBeforeDuplicateSlot() {
    var posts = new Slot(new Name("posts"), 1, 0, 3);
    var foreign = Part.of(role("shapes:frame", SpatialClass.BODY, Scope.UNSCOPED), "a", STONE);

    assertCause(
        Cause.FOREIGN_ROLE,
        sweep(List.of(), List.of(posts)),
        sweep(List.of(new Section(0, 0, foreign)), List.of(posts)));
  }

  @Test
  void anElementWithAForeignRoleSetsNoCellAndTheOthersAreStillLowered() {
    Lowerer lowerer =
        element ->
            List.of(
                new Form.Solid(
                    box(0, 0),
                    Part.of(
                        element.name().text().equals("b")
                            ? role("shapes:frame", SpatialClass.BODY, Scope.UNSCOPED)
                            : BODY,
                        "a",
                        STONE)));
    var site = site(extension("a", Map.of()), extension("b", Map.of()), extension("c", Map.of()));

    List<Lowered> lowered = lower(site, List.of(slab(List.of(), lowerer)));

    assertInstanceOf(Lowered.Composed.class, lowered.get(0));
    assertEquals(
        new Lowered.Unresolved(site.extensions().get(1), Cause.FOREIGN_ROLE), lowered.get(1));
    assertInstanceOf(Lowered.Composed.class, lowered.get(2));
  }

  @Test
  void aRefusedElementIsRefusedAndTheOthersAreStillLoweredInNameOrder() {
    var order = new ArrayList<String>();
    Lowerer lowerer =
        element -> {
          order.add(element.name().text());
          if (element.name().text().equals("b")) {
            throw new LoweringRefusal();
          }

          return List.of(new Form.Solid(box(0, 0), Part.of(BODY, "a", STONE)));
        };
    var site = site(extension("a", Map.of()), extension("b", Map.of()), extension("c", Map.of()));

    List<Lowered> lowered = lower(site, List.of(slab(List.of(), lowerer)));

    assertEquals(List.of("a", "b", "c"), order);
    assertInstanceOf(Lowered.Composed.class, lowered.get(0));
    assertEquals(new Lowered.Unresolved(site.extensions().get(1), Cause.REFUSED), lowered.get(1));
    assertInstanceOf(Lowered.Composed.class, lowered.get(2));
  }

  @Test
  void aRefusalKeepsItsMessageAndOneWithNoneOrAnEmptyOneKeepsNoReason() {
    Lowerer lowerer =
        element -> {
          switch (element.name().text()) {
            case "a" -> throw new LoweringRefusal("span must be at least 2 cells");
            case "b" -> throw new LoweringRefusal("");
            default -> throw new LoweringRefusal();
          }
        };
    var site = site(extension("a", Map.of()), extension("b", Map.of()), extension("c", Map.of()));

    List<Lowered> lowered = lower(site, List.of(slab(List.of(), lowerer)));

    assertEquals(
        Lowered.Unresolved.refused(site.extensions().get(0), "span must be at least 2 cells"),
        lowered.get(0));
    assertEquals("span must be at least 2 cells", ((Lowered.Unresolved) lowered.get(0)).reason());
    assertEquals("", ((Lowered.Unresolved) lowered.get(1)).reason());
    assertEquals("", ((Lowered.Unresolved) lowered.get(2)).reason());
  }

  @Test
  void aLowererReadsAnOptionalIntegerListAndRefusesAWrongLengthItself() {
    // One radius for each of two inner corners, as a kind that bends a line at its corners reads.
    var radius = new Name("radius");
    Lowerer lowerer =
        element -> {
          if (!element.has(radius)) {
            return List.of(new Form.Solid(box(0, 0), Part.of(BODY, "a", STONE)));
          }
          List<Long> radii = element.integers(radius);
          if (radii.size() != 2) {
            throw new LoweringRefusal("radius has " + radii.size() + " entries for 2 corners");
          }

          return List.of(new Form.Solid(box(0, radii.get(1)), Part.of(BODY, "a", STONE)));
        };
    var site =
        site(
            extension("a", Map.of("radius", new Site.MemberValue.IntegersValue(List.of(0L, 3L)))),
            extension("b", Map.of("radius", new Site.MemberValue.IntegersValue(List.of(1L)))),
            extension("c", Map.of()));

    List<Lowered> lowered =
        lower(site, List.of(slab(List.of(Member.optional(Member.integers(radius))), lowerer)));

    assertEquals(4, assertInstanceOf(Lowered.Composed.class, lowered.get(0)).cells().size());
    assertEquals(
        Lowered.Unresolved.refused(site.extensions().get(1), "radius has 1 entries for 2 corners"),
        lowered.get(1));
    assertEquals(1, assertInstanceOf(Lowered.Composed.class, lowered.get(2)).cells().size());
  }

  @Test
  void aLowererThatGivesNullOrANullFormEndsTheLowering() {
    var site = site(extension("slab", Map.of()));
    var holdingNull = new ArrayList<Form>();
    holdingNull.add(null);

    assertThrows(
        NullPointerException.class, () -> lower(site, List.of(slab(List.of(), _ -> null))));
    assertThrows(
        NullPointerException.class, () -> lower(site, List.of(slab(List.of(), _ -> holdingNull))));
  }

  @Test
  void anUncheckedExceptionOrAnErrorOfALowererPropagatesUnchanged() {
    var site = site(extension("slab", Map.of()));
    var unchecked = new IllegalStateException("from the lowerer");
    var error = new AssertionError("from the lowerer");

    assertEquals(
        unchecked,
        assertThrows(
            IllegalStateException.class,
            () ->
                lower(
                    site,
                    List.of(
                        slab(
                            List.of(),
                            _ -> {
                              throw unchecked;
                            })))));
    assertEquals(
        error,
        assertThrows(
            AssertionError.class,
            () ->
                lower(
                    site,
                    List.of(
                        slab(
                            List.of(),
                            _ -> {
                              throw error;
                            })))));
  }

  @Test
  void theElementGivesItsNameAndTheValueOfEachMemberItsKindDeclares() {
    var members =
        List.of(
            new Member(new Name("area"), Member.Type.BOX),
            new Member(new Name("height"), Member.Type.INTEGER),
            new Member(new Name("block"), Member.Type.RESOURCE_ID));
    var values =
        Map.<String, Site.MemberValue>of(
            "area",
            new Site.MemberValue.BoxValue(new Box(new Position(-1, 2, -3), new Position(4, 5, 6))),
            "height",
            new Site.MemberValue.IntegerValue(Long.MIN_VALUE),
            "block",
            new Site.MemberValue.ResourceIdValue("minecraft:stone"));
    var read = new ArrayList<Object>();
    var failures = new ArrayList<Class<?>>();
    Lowerer lowerer =
        element -> {
          read.add(element.name().text());
          read.add(element.box(new Name("area")));
          read.add(element.integer(new Name("height")));
          read.add(element.resourceId(new Name("block")));

          failures.add(thrown(() -> element.box(new Name("height"))));
          failures.add(thrown(() -> element.integer(new Name("block"))));
          failures.add(thrown(() -> element.resourceId(new Name("area"))));
          failures.add(thrown(() -> element.box(new Name("depth"))));
          failures.add(thrown(() -> element.box(null)));
          failures.add(thrown(() -> element.integer(null)));
          failures.add(thrown(() -> element.resourceId(null)));

          return List.of();
        };

    lower(site(extension("gate", values)), List.of(slab(members, lowerer)));

    assertEquals(
        List.of(
            "gate",
            new Box(new Position(-1, 2, -3), new Position(4, 5, 6)),
            Long.MIN_VALUE,
            "minecraft:stone"),
        read);
    assertEquals(
        List.of(
            IllegalArgumentException.class,
            IllegalArgumentException.class,
            IllegalArgumentException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            NullPointerException.class,
            NullPointerException.class),
        failures);
  }

  // The class of what the read of a member throws, or `Void` when it returns.
  private static Class<?> thrown(Runnable read) {
    try {
      read.run();
      return Void.class;
    } catch (IllegalArgumentException | NullPointerException e) {
      return e.getClass();
    }
  }
}
