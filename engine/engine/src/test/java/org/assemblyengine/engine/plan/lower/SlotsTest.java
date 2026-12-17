package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Pins how a part element binds to a slot of its host's sweep: the slot's points and the way each
/// faces, the stamps they give, the dependency on the host and the findings of a binding that does
/// not hold.
class SlotsTest {
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState STAIRS =
      new BlockState("minecraft:oak_stairs", Map.of("facing", "east"));
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 7, 15));

  /// The example path: east from (2, 0, 8) to (8, 0, 8), then north to (8, 0, 2).
  private static final List<Anchor> PATH = List.of(at(2, 0, 8), at(8, 0, 8), at(8, 0, 2));

  /// The example slot.
  private static final Slot POSTS = slot("posts", 1, 0, 3);

  /// Parts that show where a stamp lands and how it turns: stone at the origin, dirt one cell east
  /// of it, and stairs facing east above it.
  private static final Map<Position, Part> MARKERS =
      Map.of(
          new Position(0, 0, 0), Part.of(BODY, "a", STONE),
          new Position(1, 0, 0), Part.of(BODY, "a", DIRT),
          new Position(0, 1, 0), Part.of(BODY, "a", STAIRS));

  private static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  // A `track` element, whose lowerer gives the forms the test gives for its name.
  private static Site.Extension track(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, "track", Map.of(), Map.of());
  }

  // A `stud` element, a part element on the host and the slot.
  private static Site.Extension stud(String name, String host, String slot) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        "stud",
        Map.of(
            Lowers.Parts.HOST,
            new Site.MemberValue.ElementValue(host),
            Lowers.Parts.SLOT,
            new Site.MemberValue.SlotValue(slot)),
        Map.of());
  }

  private static SortedMap<String, Role> roles() {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);

    return roles;
  }

  // The kinds `track`, whose lowerer gives the forms of the element's name and refuses an element
  // the map does not hold, and `stud`, a part kind of no members with the part lowerer.
  private static List<Registration> kinds(Map<String, List<Form>> forms, PartLowerer studs) {
    var track =
        new Registration(
            "track",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(element -> {
              List<Form> given = forms.get(element.name().text());
              if (given == null) {
                throw new LoweringRefusal();
              }

              return given;
            }),
            roles());
    var stud =
        new Registration(
            "stud", COMPONENT, List.of(), List.of(), List.of(), new Lowers.Parts(studs), roles());

    return List.of(track, stud);
  }

  // What each element lowers to, by name.
  private static Map<String, Lowered> lower(
      List<Site.Extension> extensions, Map<String, List<Form>> forms, PartLowerer studs) {
    var sorted = new TreeMap<String, Site.Extension>();
    extensions.forEach(extension -> sorted.put(extension.name(), extension));

    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            List.copyOf(sorted.values()),
            List.of(),
            List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, kinds(forms, studs), PlanData.airChunk(), registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  // The registry of [PlanData#registry] with stairs whose `facing` is declared.
  private static Registry registry() {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    blocks.put(
        "minecraft:oak_stairs",
        RegistryFixtures.family(
            new Registry.States(
                Map.of("facing", List.of("north", "south", "west", "east")),
                Map.of("facing", "north"))));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  // The content of each cell an element sets, written as its block and its properties.
  private static Map<Position, String> contents(Lowered lowered) {
    var contents = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    assertInstanceOf(Lowered.Composed.class, lowered)
        .cells()
        .forEach((at, cell) -> contents.put(at, cell.block() + cell.properties()));

    return contents;
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  private static Form sweep(Slot... slots) {
    return new Form.Sweep(PATH, List.of(), List.of(slots));
  }

  private static Slot slot(String name, long across, long up, long every) {
    return new Slot(new Name(name), across, up, every);
  }

  // The points of indices 0, 3 and 6 face east, so
  // their stamps are not turned and are moved south of the path, and those of indices 9 and 12
  // face north, so their stamps are turned three times and moved east of it. The part element
  // comes before its host by name and is resolved after it.
  @Test
  void aPartElementStampsItsPartsAtEachPointOfItsSlotTurnedTheWayItFaces() {
    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of("road", List.of(sweep(POSTS))),
            _ -> MARKERS);

    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (long x : List.of(2L, 5L, 8L)) {
      expected.put(new Position(x, 0, 9), "minecraft:stone{}");
      expected.put(new Position(x + 1, 0, 9), "minecraft:dirt{}");
      expected.put(new Position(x, 1, 9), "minecraft:oak_stairs{facing=east}");
    }

    for (long z : List.of(5L, 2L)) {
      expected.put(new Position(9, 0, z), "minecraft:stone{}");
      expected.put(new Position(9, 0, z - 1), "minecraft:dirt{}");
      expected.put(new Position(9, 1, z), "minecraft:oak_stairs{facing=north}");
    }

    assertEquals(expected, contents(lowered.get("post")));
    // A sweep of no sections sets no cell, and its slot is still found.
    assertEquals(Map.of(), contents(lowered.get("road")));
  }

  // Points one cell apart give stamps whose dirt and stone meet in a
  // cell, and the later stamp's stone outranks the earlier's dirt there. A point faces south, west
  // or north as its segment does, and moves `up` cells up.
  @Test
  void theStampsOfPointsThatMeetRankByTheirOrderAndEachFacesItsSegment() {
    var path = List.of(at(1, 0, 1), at(3, 0, 1), at(3, 0, 3), at(1, 0, 3), at(1, 0, 1));

    Map<String, Lowered> lowered =
        lower(
            List.of(track("loop"), stud("bolt", "loop", "studs")),
            Map.of(
                "loop", List.of(new Form.Sweep(path, List.of(), List.of(slot("studs", 0, 2, 1))))),
            _ ->
                Map.of(
                    new Position(0, 0, 0),
                    Part.of(BODY, "a", STONE),
                    new Position(1, 0, 0),
                    Part.of(BODY, "a", DIRT)));

    Map<Position, String> contents = contents(lowered.get("bolt"));
    // The path's nine cells are eight, since it ends where it starts, and each is stone at y 2,
    // the stone of its own stamp outranking the dirt of the stamp before. The first segment's last
    // cell is the point of index 2, which faces east.
    for (long[] cell :
        new long[][] {{1, 1}, {2, 1}, {3, 1}, {3, 2}, {3, 3}, {2, 3}, {1, 3}, {1, 2}}) {
      assertEquals("minecraft:stone{}", contents.get(new Position(cell[0], 2, cell[1])));
    }
    // The dirt of the point at (3, 2, 1), facing east, lands at (4, 2, 1); that of (3, 2, 3),
    // facing south, at (3, 2, 4); that of (1, 2, 3), facing west, at (0, 2, 3); and the last
    // point, (1, 2, 1) facing north, puts its dirt at (1, 2, 0).
    assertEquals("minecraft:dirt{}", contents.get(new Position(4, 2, 1)));
    assertEquals("minecraft:dirt{}", contents.get(new Position(3, 2, 4)));
    assertEquals("minecraft:dirt{}", contents.get(new Position(0, 2, 3)));
    assertEquals("minecraft:dirt{}", contents.get(new Position(1, 2, 0)));
    assertEquals(12, contents.size());
  }

  // A host that is no element, a host with no slot of the name,
  // and a host that is a part element, whose forms hold no slot, each give `unknown_slot` alone.
  @Test
  void aPartElementWhoseHostHasNoSuchSlotGetsUnknownSlot() {
    Map<String, Lowered> lowered =
        lower(
            List.of(
                track("road"),
                stud("post", "road", "posts"),
                stud("absent", "nobody", "posts"),
                stud("misnamed", "road", "rails"),
                stud("perched", "post", "posts")),
            Map.of("road", List.of(sweep(POSTS))),
            _ -> MARKERS);

    assertEquals(Set.of(Cause.UNKNOWN_SLOT), causes(lowered.get("absent")));
    assertEquals(Set.of(Cause.UNKNOWN_SLOT), causes(lowered.get("misnamed")));
    assertEquals(Set.of(Cause.UNKNOWN_SLOT), causes(lowered.get("perched")));
    assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
  }

  // A part element on itself is in a cycle, and one
  // whose host was refused gets `dependency`, though its own part lowerer refused it too.
  @Test
  void theHostIsADependency() {
    Map<String, Lowered> lowered =
        lower(
            List.of(
                track("road"),
                stud("selfish", "selfish", "posts"),
                stud("orphan", "road", "posts"),
                stud("sulk", "road", "posts")),
            Map.of(),
            element -> {
              if (element.name().text().equals("sulk")) {
                throw new LoweringRefusal();
              }

              return MARKERS;
            });

    assertEquals(Set.of(Cause.CYCLE), causes(lowered.get("selfish")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("orphan")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("sulk")));
    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("road")));
  }

  // A part element whose part lowerer refuses it on a host that lowers gets
  // `refused`.
  @Test
  void aRefusedPartElementOnAGoodHostIsRefused() {
    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("sulk", "road", "posts")),
            Map.of("road", List.of(sweep(POSTS))),
            _ -> {
              throw new LoweringRefusal();
            });

    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("sulk")));
  }

  // A slot moved past the bounds at any cell of the path sets no cell and marks the
  // part element outside, though its points would be inside. The host, whose own sweep stays
  // inside, is not outside. A slot that only a sweep's sections reach past the bounds with still
  // gives its points, so a host outside the bounds still serves its slots.
  @Test
  void aSlotThatReachesPastTheBoundsContributesNothing() {
    // Moved 7 cells across, the path's second segment lies at x 15 and its first at z 15, both
    // inside, while every 100 puts the only point at index 0. Moved 8, the first segment is at z
    // 16.
    var inside = slot("inside", 7, 0, 100);
    var past = slot("past", 8, 0, 100);
    var profile = List.of(new Section(0, 0, Part.of(BODY, "a", STONE)));
    var wide = List.of(new Section(20, 0, Part.of(BODY, "a", STONE)));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                track("road"),
                track("wide"),
                stud("near", "road", "inside"),
                stud("far", "road", "past"),
                stud("beside", "wide", "inside")),
            Map.of(
                "road",
                List.of(new Form.Sweep(PATH, profile, List.of(inside, past))),
                "wide",
                List.of(new Form.Sweep(PATH, wide, List.of(inside)))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", DIRT)));

    var far = assertInstanceOf(Lowered.Composed.class, lowered.get("far"));
    assertTrue(far.outside());
    assertEquals(Map.of(), far.cells());

    var near = assertInstanceOf(Lowered.Composed.class, lowered.get("near"));
    assertEquals(List.of(new Position(2, 0, 15)), List.copyOf(near.cells().keySet()));
    assertEquals(false, near.outside());
    assertEquals(false, assertInstanceOf(Lowered.Composed.class, lowered.get("road")).outside());
    assertTrue(assertInstanceOf(Lowered.Composed.class, lowered.get("wide")).outside());

    var beside = assertInstanceOf(Lowered.Composed.class, lowered.get("beside"));
    assertEquals(List.of(new Position(2, 0, 15)), List.copyOf(beside.cells().keySet()));
  }

  // A later segment's first cell is a cell of the segment before, so only that
  // segment's right moves it. Here the corner (8, 0, 16) moved by the second segment's right is
  // (7, 0, 16), outside the bounds, though every cell of the path moved by its own segment's right
  // is inside, so the part element gets its contribution.
  @Test
  void aCornerMovedByTheLaterSegmentsRightIsNoCellOfThePath() {
    var path = List.of(at(2, 0, 16), at(8, 0, 16), at(8, 0, 10));

    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of(
                "road", List.of(new Form.Sweep(path, List.of(), List.of(slot("posts", -1, 0, 1))))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", STONE)));

    var post = assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
    assertEquals(false, post.outside());

    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (long x = 2; x <= 8; x++) {
      expected.put(new Position(x, 0, 15), "minecraft:stone{}");
    }

    for (long z = 10; z <= 14; z++) {
      expected.put(new Position(7, 0, z), "minecraft:stone{}");
    }

    assertEquals(expected, contents(post));
  }

  // A path may repeat an anchor after its first segment, which gives a segment of
  // one cell. That cell is the corner the segment before ended on, so it is no point and no cell
  // to move, and the path's thirteen cells are those of the causeway.
  @Test
  void aRepeatedAnchorAfterTheFirstSegmentAddsNoCell() {
    var path = List.of(at(2, 0, 8), at(8, 0, 8), at(8, 0, 8), at(8, 0, 2));

    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of(
                "road", List.of(new Form.Sweep(path, List.of(), List.of(slot("posts", 1, 0, 3))))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", STONE)));

    var post = assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
    assertEquals(false, post.outside());

    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (Position at :
        List.of(
            new Position(2, 0, 9),
            new Position(5, 0, 9),
            new Position(8, 0, 9),
            new Position(9, 0, 5),
            new Position(9, 0, 2))) {
      expected.put(at, "minecraft:stone{}");
    }

    assertEquals(expected, contents(post));
  }

  // A later segment moves the cells after its first by its own right, and its
  // second cell is one of them. Here the second cell (8, 0, 19) moves to (3, 0, 19), outside the
  // bounds, while the corner (8, 0, 20) moved by the segment before's right is (8, 0, 15) and the
  // path's last cell moves to (3, 0, 10), both inside. A check of the corner and the last cell
  // alone would miss it.
  @Test
  void aLaterSegmentsSecondCellMovedPastTheBoundsMakesTheSlotOutside() {
    var path = List.of(at(2, 0, 20), at(8, 0, 20), at(8, 0, 10));

    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of(
                "road", List.of(new Form.Sweep(path, List.of(), List.of(slot("posts", -5, 0, 1))))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", STONE)));

    var post = assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
    assertTrue(post.outside());
    assertEquals(Map.of(), post.cells());
  }

  // The second cell of a diagonal later segment is rounded the way the cells of a
  // segment are, by the floor of (2 * d + n) / (2 * n) on each axis. From (2, 0, 15)
  // toward (12, 0, 12) it is (3, 0, 15), not (3, 0, 14), so the slot's one cell across moves it to
  // z 16, outside the bounds, while the corner and the last cell move to cells inside.
  @Test
  void aDiagonalLaterSegmentsSecondCellIsRoundedTheWayItsCellsAre() {
    var path = List.of(at(2, 0, 5), at(2, 0, 15), at(12, 0, 12));

    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of(
                "road", List.of(new Form.Sweep(path, List.of(), List.of(slot("posts", 1, 0, 1))))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", STONE)));

    var post = assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
    assertTrue(post.outside());
    assertEquals(Map.of(), post.cells());
  }

  // The slot's `every` counts the cells of the whole path, not those of each
  // segment. The causeway path's thirteen cells with `every` 4 give the points of indices 0, 4, 8
  // and 12: (2, 0, 8) and (6, 0, 8) on the first segment, (8, 0, 6) and (8, 0, 2) on the second,
  // each moved one cell across.
  @Test
  void everyCountsAlongTheWholePath() {
    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of("road", List.of(sweep(slot("posts", 1, 0, 4)))),
            _ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "a", STONE)));

    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (Position at :
        List.of(
            new Position(2, 0, 9),
            new Position(6, 0, 9),
            new Position(9, 0, 6),
            new Position(9, 0, 2))) {
      expected.put(at, "minecraft:stone{}");
    }

    assertEquals(expected, contents(lowered.get("post")));
  }

  // A slot whose move takes a cell of the path to a coordinate a `long` cannot hold
  // marks the part element outside rather than overflowing.
  @Test
  void aSlotMovedPastWhatALongHoldsIsOutside() {
    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), stud("post", "road", "posts")),
            Map.of("road", List.of(sweep(slot("posts", Long.MAX_VALUE, Long.MAX_VALUE, 1)))),
            _ -> MARKERS);

    var post = assertInstanceOf(Lowered.Composed.class, lowered.get("post"));
    assertTrue(post.outside());
    assertEquals(Map.of(), post.cells());
  }

  // Two slots of one name are a duplicate slot, in one sweep or in two.
  @Test
  void twoSlotsOfOneNameAreADuplicateSlot() {
    var again = slot("posts", 0, 1, 2);

    for (List<Form> forms :
        List.of(List.of(sweep(POSTS, again)), List.of(sweep(POSTS), sweep(again)))) {
      Map<String, Lowered> lowered =
          lower(List.of(track("road")), Map.of("road", forms), _ -> MARKERS);

      assertEquals(Set.of(Cause.DUPLICATE_SLOT), causes(lowered.get("road")));
    }
  }

  // A part lowerer that gives null, or a map with a null key or value, ends the
  // plan.
  @Test
  void aPartLowerersNullEndsThePlan() {
    Map<Position, Part> withNull = new HashMap<>();
    withNull.put(new Position(0, 0, 0), null);
    Map<Position, Part> withNullKey = new HashMap<>();
    withNullKey.put(null, Part.of(BODY, "a", STONE));

    for (Map<Position, Part> given : Arrays.asList(null, withNull, withNullKey)) {
      assertThrows(
          NullPointerException.class,
          () ->
              lower(
                  List.of(track("road"), stud("post", "road", "posts")),
                  Map.of("road", List.of(sweep(POSTS))),
                  _ -> given));
    }
  }

  // A part of a role the component did not register is a foreign role, even with no host to stamp
  // it on, where a valid part would get `unknown_slot`.
  @Test
  void aPartOfAForeignRoleIsAForeignRole() {
    var scoped = new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.SCOPED);

    Map<String, Lowered> lowered =
        lower(
            List.of(stud("post", "nobody", "posts")),
            Map.of(),
            _ -> Map.of(new Position(0, 0, 0), Part.of(scoped, "a", STONE)));

    assertEquals(Set.of(Cause.FOREIGN_ROLE), causes(lowered.get("post")));
  }

  // The element a part lowerer reads declares neither `on` nor `slot`.
  @Test
  void aPartLowerersElementHoldsNoHostOrSlot() {
    var called = new ArrayList<String>();

    lower(
        List.of(track("road"), stud("post", "road", "posts")),
        Map.of("road", List.of(sweep(POSTS))),
        element -> {
          assertThrows(IllegalArgumentException.class, () -> element.element(new Name("on")));
          assertThrows(IllegalArgumentException.class, () -> element.integer(new Name("slot")));
          assertThrows(IllegalArgumentException.class, () -> element.resourceId(new Name("slot")));

          called.add(element.name().text());

          return MARKERS;
        });

    assertEquals(List.of("post"), called);
  }

  // A part element is no element an anchor can name: its forms hold no mark, so an anchor of its
  // name gets `unknown_anchor` and depends on it.
  @Test
  void aPartElementPublishesNoMark() {
    Map<String, Lowered> lowered =
        lower(
            List.of(track("road"), track("span"), stud("post", "road", "posts")),
            Map.of(
                "road",
                List.of(sweep(POSTS)),
                "span",
                List.of(
                    new Form.Mark(
                        new Name("top"), new Anchor.Named(new Name("post"), new Name("top"))))),
            _ -> MARKERS);

    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(lowered.get("span")));
  }
}
