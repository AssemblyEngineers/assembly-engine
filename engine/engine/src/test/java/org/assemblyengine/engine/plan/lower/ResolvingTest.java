package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins how the engine resolves the anchors of an element's forms, what a stamp, a sweep, a columns
/// and a removal contribute, and the order and the findings that the dependencies between elements
/// give, and the seam cells of a sweep.
class ResolvingTest {
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role EDGE =
      new Role(new RoleName("shapes:edge"), SpatialClass.EDGE, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final Part STONE_PART = Part.of(BODY, "a", STONE);
  private static final Part DIRT_PART = Part.of(BODY, "a", DIRT);
  private static final Member BASE = Member.optional(new Name("base"), Member.Type.ELEMENT);
  private static final Member OTHER = Member.optional(new Name("other"), Member.Type.ELEMENT);

  /// The cells of two chunks side by side, 16 layers from y 0.
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));

  /// A snapshot whose chunk at the origin is stone in layers 0 and 1 and air above, and whose chunk
  /// to the east holds no cells.
  private static final StoredSnapshot GROUND =
      new StoredSnapshot(
          "minecraft:overworld",
          0,
          0,
          16,
          new Snapshot.Area(0, 0, 2, 1),
          List.of(
              new SnapshotChunk.Ok(
                  new ChunkPos(0, 0),
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14))),
              PlanData.unsafe(1, 0)));

  @Test
  void takesFollowOnlyWinningOwnedPartsOfEachCopy() {
    var p = new Position(1, 0, 0);
    var q = new Position(2, 0, 0);
    var r = new Position(3, 0, 0);
    var parts = new TreeMap<Position, Part>();
    parts.put(p, STONE_PART);
    parts.put(q, Part.of(EDGE, "a", STONE));
    parts.put(r, STONE_PART);
    var take = new Form.Take(BASE, parts.keySet());
    List<Form> forms =
        List.of(
            new Form.Cells(parts, List.of(take)),
            new Form.Stamp(at(8, 1, 4), 1, parts, List.of(take)),
            new Form.Stamp(at(8, 1, 8), 2, parts, List.of(take)),
            new Form.Cells(Map.of(r, DIRT_PART)));
    var element = inset("a", Map.of("base", new Site.MemberValue.ElementValue("b")), Map.of());
    var site = site(element);
    var registration = insetKind(forms);
    var elements = Elements.empty();
    elements.bound().put("a", new Bound(element, registration));
    var inputs = new Lowering.Inputs(site, GROUND, registry(), Map.of(), Map.of(), Map.of());
    var resolver = new Resolver(LoweringContext.of(inputs), elements);
    Resolution resolved = resolver.resolution("a", forms, new TreeMap<>(), _ -> Optional.empty());

    assertEquals(
        List.of(
            new Resolution.Take(BASE, Optional.of("b"), List.of(p)),
            new Resolution.Take(
                BASE, Optional.of("b"), List.of(new Position(8, 1, 5), new Position(8, 1, 7))),
            new Resolution.Take(
                BASE, Optional.of("b"), List.of(new Position(5, 1, 8), new Position(7, 1, 8)))),
        resolved.takes());
    assertTrue(resolved.readCells().containsKey(q));
    assertTrue(!resolved.cells().containsKey(q));
    assertEquals(DIRT.block(), resolved.cells().get(r).block());

    var lowered = TestLowering.lower(site, List.of(registration), GROUND, registry());
    var refused = assertInstanceOf(Lowered.Unresolved.class, lowered.getFirst());
    assertTrue(refused.causes().contains(Cause.REFUSED));
    assertTrue(refused.reason().contains("Remove the take"));
  }

  @Test
  void takesResolveOnlyTheKindsOwnMemberInTheSameAssembly() {
    var kind = insetKind(List.of());
    var defaults = Map.of("base", new Site.Default("b", new Site.MemberValue.ElementValue("b")));
    var bound = new Bound(inset("yard.a", Map.of(), defaults), kind);
    assertEquals(Optional.of("yard.b"), bound.takeTarget(BASE));
    assertEquals(
        Optional.empty(), bound.takeTarget(Member.required(BASE.name(), Member.Type.ELEMENT)));
    assertEquals(
        Optional.empty(), new Bound(inset("a", Map.of(), Map.of()), kind).takeTarget(BASE));
    for (String name : List.of("a", "yard.a", "other.b")) {
      var value = new Site.MemberValue.ElementValue(name);
      var reference = new Bound(inset("yard.a", Map.of("base", value), Map.of()), kind);
      assertEquals(Optional.empty(), reference.takeTarget(BASE));
    }
    var foreign =
        new Bound(
            inset("a", Map.of("base", new Site.MemberValue.ElementValue("other.b")), Map.of()),
            kind);
    assertEquals(Optional.empty(), foreign.takeTarget(BASE));
  }

  @Test
  void aFilteredDeclarationStillBlocksAnUnboundMember() {
    var parts = new TreeMap<Position, Part>();
    parts.put(new Position(1, 0, 0), Part.of(EDGE, "a", STONE));
    var cells = new Form.Cells(parts, List.of(new Form.Take(BASE, parts.keySet())));
    var site = site(inset("a", Map.of(), Map.of()));
    var lowered = TestLowering.lower(site, List.of(insetKind(List.of(cells))), GROUND, registry());
    var refused = assertInstanceOf(Lowered.Unresolved.class, lowered.getFirst());
    assertTrue(refused.causes().contains(Cause.REFUSED));
    assertTrue(refused.reason().contains("base"));
  }

  @Test
  void reversingSelfReferencesKeepsTheSameRefusal() {
    var self = new Site.MemberValue.ElementValue("a");
    var site = site(inset("a", Map.of("base", self, "other", self), Map.of()));
    var parts = new TreeMap<Position, Part>();
    parts.put(new Position(1, 0, 0), STONE_PART);
    var takes = List.of(new Form.Take(OTHER, parts.keySet()), new Form.Take(BASE, parts.keySet()));
    var refusals = new ArrayList<Lowered.Unresolved>();
    for (var order : List.of(takes, takes.reversed())) {
      var kind = insetKind(List.of(new Form.Cells(parts, order)));
      var lowered = TestLowering.lower(site, List.of(kind), GROUND, registry());
      refusals.add(assertInstanceOf(Lowered.Unresolved.class, lowered.getFirst()));
    }
    assertEquals(refusals.getFirst(), refusals.getLast());
    assertTrue(refusals.getFirst().reason().contains("base"));
  }

  /// An insetlet with its explicit and default member values already bound.
  private static Site.Extension inset(
      String name, Map<String, Site.MemberValue> members, Map<String, Site.Default> defaults) {
    return new Site.Extension(
        name,
        new Place.Position("inset.ae", 1, 7),
        COMPONENT,
        "insetlet",
        members,
        Map.of(),
        defaults);
  }

  /// The kind publishes both roles and declares two optional targets.
  private static Registration insetKind(List<Form> forms) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(EDGE.name().text(), EDGE);
    return new Registration(
        "insetlet",
        COMPONENT,
        List.of(BASE, OTHER),
        List.of(),
        List.of(),
        new Lowers.Forms(_ -> forms),
        roles);
  }

  /// The inset owns only its body, leaving edge cells visible to ordinary facets.
  private static Site site(Site.Extension element) {
    var roles = new TreeSet<String>();
    roles.add(BODY.name().text());
    return new Site(
        "minecraft:overworld",
        BOUNDS,
        List.of(),
        List.of(element),
        List.of(),
        List.of(),
        Map.of("a", roles));
  }

  // An extension element of `slab`.
  private static Site.Extension extension(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, "slab", Map.of(), Map.of());
  }

  // What each element lowers to, by name, against the ground snapshot and the registry of
  // [#registry]: the elements the forms name, which lower to them, and the refused ones, whose
  // lowerer refuses them.
  private static Map<String, Lowered> lower(Map<String, List<Form>> forms, String... refused) {
    return lower(List.of(), forms, refused);
  }

  // What each element lowers to, as [#lower(Map, String...)] gives, in a site that also holds the
  // `cells` elements.
  private static Map<String, Lowered> lower(
      List<Site.Element> cells, Map<String, List<Form>> forms, String... refused) {
    return lower(BOUNDS, cells, forms, refused);
  }

  // What each element lowers to, as [#lower(List, Map, String...)] gives, in a site of the bounds.
  private static Map<String, Lowered> lower(
      Box bounds, List<Site.Element> cells, Map<String, List<Form>> forms, String... refused) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(EDGE.name().text(), EDGE);

    var registration =
        new Registration(
            "slab",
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
            roles);

    var names = new TreeSet<String>(forms.keySet());
    names.addAll(List.of(refused));

    var site =
        new Site(
            "minecraft:overworld",
            bounds,
            cells,
            names.stream().map(ResolvingTest::extension).toList(),
            List.of(),
            List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element : TestLowering.lower(site, List.of(registration), GROUND, registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  // What the forms of one element named `slab` lower to.
  private static Lowered lowerOne(Form... forms) {
    return lower(Map.of("slab", List.of(forms))).get("slab");
  }

  // The cells an element sets, by the block of each.
  private static Map<Position, String> blocks(Lowered lowered) {
    var blocks = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    assertInstanceOf(Lowered.Composed.class, lowered)
        .cells()
        .forEach((at, cell) -> blocks.put(at, cell.block()));

    return blocks;
  }

  // The causes of an element that cannot be lowered.
  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  /// The registry of [PlanData#registry] with blocks whose properties are directional: stairs with
  /// a declared `facing`, a pillar whose declared `facing` holds none of the four horizontal
  /// directions, a log with a declared `axis`, a sign with a declared `rotation`, a fence with the
  /// four sides, and a rail, a hopper and a wall whose `west` has values the other sides have not,
  /// whose directional properties are undeclared.
  private static Registry registry() {
    var blocks = new LinkedHashMap<>(PlanData.registry().blocks());
    blocks.put(
        "minecraft:oak_stairs",
        family(
            Map.of(
                "facing", List.of("north", "south", "west", "east"),
                "half", List.of("top", "bottom")),
            Map.of("facing", "north", "half", "bottom")));
    blocks.put(
        "minecraft:oak_log", family(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y")));

    var rotations = new ArrayList<String>();
    for (int r = 0; r < 16; r++) {
      rotations.add(Integer.toString(r));
    }

    blocks.put("fixture:sign", family(Map.of("rotation", rotations), Map.of("rotation", "0")));

    List<String> sides = List.of("true", "false");
    blocks.put(
        "minecraft:oak_fence",
        family(
            Map.of("north", sides, "east", sides, "south", sides, "west", sides),
            Map.of("north", "false", "east", "false", "south", "false", "west", "false")));
    blocks.put(
        "minecraft:rail",
        family(
            Map.of("shape", List.of("north_south", "east_west", "ascending_east")),
            Map.of("shape", "north_south")));
    blocks.put(
        "minecraft:hopper",
        family(Map.of("facing", List.of("down", "north", "east")), Map.of("facing", "down")));
    blocks.put(
        "fixture:pillar", family(Map.of("facing", List.of("up", "down")), Map.of("facing", "up")));
    blocks.put(
        "fixture:wall",
        family(
            Map.of("north", sides, "east", sides, "south", sides, "west", List.of("true", "tall")),
            Map.of("north", "false", "east", "false", "south", "false", "west", "true")));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }

  private static Registry.Family family(
      Map<String, List<String>> properties, Map<String, String> defaults) {
    return RegistryFixtures.family(new Registry.States(properties, defaults));
  }

  private static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  private static Anchor below(Anchor from, String... passes) {
    return new Anchor.GroundBelow(from, List.of(passes));
  }

  private static Form stamp(Anchor origin, int turns, Part part) {
    return new Form.Stamp(origin, turns, Map.of(new Position(0, 0, 0), part));
  }

  private static Form mark(String name, Anchor at) {
    return new Form.Mark(new Name(name), at);
  }

  private static Anchor named(String element, String mark) {
    return new Anchor.Named(new Name(element), new Name(mark));
  }

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  @Test
  void aMarkSetsNoCellAndANamedAnchorResolvesToItsPosition() {
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a", List.of(mark("top", at(1, 2, 3))),
                "b",
                    List.of(
                        new Form.Stamp(
                            named("a", "top"),
                            0,
                            Map.of(
                                new Position(0, 0, 0), STONE_PART,
                                new Position(1, 0, 0), DIRT_PART)))));

    assertEquals(Map.of(), blocks(lowered.get("a")));
    assertEquals(
        Map.of(new Position(1, 2, 3), "minecraft:stone", new Position(2, 2, 3), "minecraft:dirt"),
        blocks(lowered.get("b")));
  }

  @Test
  void twoMarksOfOneNameAreADuplicateMark() {
    Lowered lowered = lowerOne(mark("top", at(0, 0, 0)), mark("top", at(1, 0, 0)));

    assertEquals(Set.of(Cause.DUPLICATE_MARK), causes(lowered));
  }

  @Test
  void aNamedAnchorOfNoElementOrOfAMarkTheElementHasNotIsUnknownOnce() {
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(
                    stamp(named("nobody", "top"), 0, STONE_PART),
                    stamp(named("b", "top"), 0, STONE_PART),
                    new Form.Solid(box(0, 5, 0, 0, 5, 0), STONE_PART)),
                "b",
                List.of(mark("side", at(0, 0, 0)))));

    // One cause for two anchors, and no cell.
    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(lowered.get("a")));
  }

  @Test
  void aGroundBelowResolvesToTheFirstGroundCellUnderItsStart() {
    Lowered lowered =
        lowerOne(
            stamp(below(at(2, 9, 0)), 0, STONE_PART),
            stamp(below(below(at(3, 9, 0))), 0, STONE_PART),
            stamp(below(at(5, 1, 0)), 0, DIRT_PART));

    // One below another finds the next ground, and the stone a read starts at is
    // never read.
    assertEquals(
        Map.of(
            new Position(2, 1, 0), "minecraft:stone",
            new Position(3, 0, 0), "minecraft:stone",
            new Position(5, 0, 0), "minecraft:dirt"),
        blocks(lowered));
    // A read that passes stone reaches below the snapshot's lowest y.
    assertEquals(
        Set.of(Cause.NO_GROUND),
        causes(lowerOne(stamp(below(at(4, 9, 0), "minecraft:stone"), 0, DIRT_PART))));
  }

  @Test
  void aReadThatReachesBelowTheSnapshotOrACellWithNoContentHasNoGround() {
    // The cell below a start at the lowest y is below the snapshot, whatever the
    // read would take for it, and so is one below a start under it.
    assertEquals(
        Set.of(Cause.NO_GROUND), causes(lowerOne(stamp(below(at(0, 0, 0)), 0, STONE_PART))));
    assertEquals(
        Set.of(Cause.NO_GROUND), causes(lowerOne(stamp(below(at(0, -9, 0)), 0, STONE_PART))));
    assertEquals(
        Set.of(Cause.NO_GROUND),
        causes(lowerOne(stamp(below(at(0, Long.MIN_VALUE, 0)), 0, STONE_PART))));
    // The chunk to the east holds no cells.
    assertEquals(
        Set.of(Cause.UNKNOWN_GROUND), causes(lowerOne(stamp(below(at(20, 9, 0)), 0, STONE_PART))));
    // Both, from two reads.
    assertEquals(
        Set.of(Cause.NO_GROUND, Cause.UNKNOWN_GROUND),
        causes(
            lowerOne(
                stamp(below(at(0, 0, 0)), 0, STONE_PART),
                stamp(below(at(20, 9, 0)), 0, STONE_PART))));
  }

  @Test
  void aStampTurnsItsOffsetsAQuarterAtATimeClockwiseSeenFromAbove() {
    Part part = STONE_PART;
    var offset = new Position(1, 0, 2);
    var cells = new TreeMap<Integer, Map<Position, String>>();

    for (int turns = 0; turns < 4; turns++) {
      cells.put(turns, blocks(lowerOne(new Form.Stamp(at(8, 4, 8), turns, Map.of(offset, part)))));
    }

    // (dx, dy, dz) to (-dz, dy, dx) for each quarter turn.
    assertEquals(Map.of(new Position(9, 4, 10), "minecraft:stone"), cells.get(0));
    assertEquals(Map.of(new Position(6, 4, 9), "minecraft:stone"), cells.get(1));
    assertEquals(Map.of(new Position(7, 4, 6), "minecraft:stone"), cells.get(2));
    assertEquals(Map.of(new Position(10, 4, 7), "minecraft:stone"), cells.get(3));
  }

  @Test
  void aStampTurnsEachDeclaredDirectionalPropertyOfItsContent() {
    Part stairs =
        Part.of(BODY, "a", new BlockState("minecraft:oak_stairs", Map.of("facing", "east")));
    Part log = Part.of(BODY, "a", new BlockState("minecraft:oak_log", Map.of("axis", "x")));
    Part sign = Part.of(BODY, "a", new BlockState("fixture:sign", Map.of("rotation", "14")));
    Part fence = Part.of(BODY, "a", new BlockState("minecraft:oak_fence", Map.of("north", "true")));
    Part unlisted = Part.of(BODY, "a", new BlockState("fixture:mystery", Map.of("facing", "east")));
    var parts =
        Map.of(
            new Position(0, 0, 0), stairs,
            new Position(1, 0, 0), log,
            new Position(2, 0, 0), sign,
            new Position(3, 0, 0), fence,
            new Position(4, 0, 0), unlisted);

    var turned =
        assertInstanceOf(Lowered.Composed.class, lowerOne(new Form.Stamp(at(8, 4, 0), 1, parts)));

    // Offsets (n, 0, 0) turn to (0, 0, n), and a property no part sets is left to
    // the plan, which gives it the block's default.
    Map<Position, Lowered.SetCell> cells = turned.cells();

    assertEquals(Map.of("facing", "south"), cells.get(new Position(8, 4, 0)).properties());
    assertEquals(Map.of("axis", "z"), cells.get(new Position(8, 4, 1)).properties());
    assertEquals(Map.of("rotation", "2"), cells.get(new Position(8, 4, 2)).properties());
    assertEquals(Map.of("east", "true"), cells.get(new Position(8, 4, 3)).properties());
    // A block the registry dump does not list is contributed as it is given.
    assertEquals(Map.of("facing", "east"), cells.get(new Position(8, 4, 4)).properties());

    var thrice =
        assertInstanceOf(
            Lowered.Composed.class,
            lowerOne(new Form.Stamp(at(8, 4, 0), 3, Map.of(new Position(0, 0, 0), stairs))));

    assertEquals("north", thrice.cells().get(new Position(8, 4, 0)).properties().get("facing"));

    // A `facing` that holds none of the four horizontal directions is declared, and a turn leaves
    // its values.
    Part pillar = Part.of(BODY, "a", new BlockState("fixture:pillar", Map.of("facing", "down")));
    assertEquals(
        Map.of("facing", "down"),
        assertInstanceOf(Lowered.Composed.class, lowerOne(stamp(at(8, 4, 0), 1, pillar)))
            .cells()
            .get(new Position(8, 4, 0))
            .properties());
  }

  @Test
  void aTurnedStampOfABlockWithAnUndeclaredDirectionalPropertyCannotBeLowered() {
    Part rail = Part.of(BODY, "a", new BlockState("minecraft:rail", Map.of()));
    Part hopper = Part.of(BODY, "a", new BlockState("minecraft:hopper", Map.of()));

    // A shape with a direction as a segment, and a facing with only some of the four.
    assertEquals(Set.of(Cause.UNDECLARED_DIRECTION), causes(lowerOne(stamp(at(0, 4, 0), 1, rail))));
    assertEquals(
        Set.of(Cause.UNDECLARED_DIRECTION), causes(lowerOne(stamp(at(0, 4, 0), 2, hopper))));
    // The four sides, one of which has values the others have not.
    Part wall = Part.of(BODY, "a", new BlockState("fixture:wall", Map.of()));
    assertEquals(Set.of(Cause.UNDECLARED_DIRECTION), causes(lowerOne(stamp(at(0, 4, 0), 1, wall))));
    // Unturned, it is placed as given.
    assertEquals(
        Map.of(new Position(0, 4, 0), "minecraft:rail"),
        blocks(lowerOne(stamp(at(0, 4, 0), 0, rail))));
  }

  @Test
  void aSweepLaysEachSectionAlongTheCellsNearestEachSegment() {
    var profile =
        List.of(new Section(0, 0, STONE_PART), new Section(1, 1, Part.of(EDGE, "a", DIRT)));

    Lowered east = lowerOne(new Form.Sweep(List.of(at(0, 4, 0), at(4, 4, 2)), profile));
    Lowered west = lowerOne(new Form.Sweep(List.of(at(4, 4, 5), at(0, 4, 8)), profile));

    // A half rounds up, and the right of a segment facing east is south, of one
    // facing west north.
    var eastCells = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (Position at :
        List.of(
            new Position(0, 4, 0),
            new Position(1, 4, 1),
            new Position(2, 4, 1),
            new Position(3, 4, 2),
            new Position(4, 4, 2))) {
      eastCells.put(at, "minecraft:stone");
      eastCells.put(new Position(at.x(), at.y() + 1, at.z() + 1), "minecraft:dirt");
    }

    assertEquals(eastCells, blocks(east));

    var westCells = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (Position at :
        List.of(
            new Position(4, 4, 5),
            new Position(3, 4, 6),
            new Position(2, 4, 7),
            new Position(1, 4, 7),
            new Position(0, 4, 8))) {
      westCells.put(at, "minecraft:stone");
      westCells.put(new Position(at.x(), at.y() + 1, at.z() - 1), "minecraft:dirt");
    }

    assertEquals(westCells, blocks(west));
  }

  @Test
  void aSweepGivesACellItReachesTwiceOnlyItsHighestPart() {
    var profile =
        List.of(
            new Section(1, 0, Part.of(BODY, "b", STONE)),
            new Section(0, 0, Part.of(BODY, "a", DIRT)));

    // East then south: the right of the second segment is west.
    Map<Position, String> corner =
        blocks(lowerOne(new Form.Sweep(List.of(at(0, 4, 0), at(2, 4, 0), at(2, 4, 2)), profile)));

    // Tag `b` outranks `a`, and a part reached twice by one section is given once.
    assertEquals("minecraft:stone", corner.get(new Position(1, 4, 0)));
    assertEquals("minecraft:dirt", corner.get(new Position(2, 4, 0)));
    assertEquals("minecraft:stone", corner.get(new Position(1, 4, 1)));
    // Of two that neither the class nor the tag ranks, the later section's.
    assertEquals(
        Map.of(new Position(0, 4, 0), "minecraft:dirt"),
        blocks(
            lowerOne(
                new Form.Sweep(
                    List.of(at(0, 4, 0), at(0, 4, 0)),
                    List.of(new Section(0, 0, STONE_PART), new Section(0, 0, DIRT_PART))))));
  }

  // The element a sweep along the path with the profile lowers to.
  private static Lowered.Composed sweptBy(List<Anchor> path, Section... profile) {
    return assertInstanceOf(
        Lowered.Composed.class, lowerOne(new Form.Sweep(path, List.of(profile))));
  }

  @Test
  void aSweepsSeamCellsAreTheCellsPastItsTwoEndsAlongTheFacingOfTheEndSegments() {
    var plain = new Section(0, 0, STONE_PART);

    // East, west, south and north: the first end's seam is one step against the way its segment
    // faces and the last end's one step along the way its segment faces.
    assertEquals(
        Set.of(new Position(2, 4, 3), new Position(7, 4, 3)),
        sweptBy(List.of(at(3, 4, 3), at(6, 4, 3)), plain).seams());
    assertEquals(
        Set.of(new Position(7, 4, 3), new Position(2, 4, 3)),
        sweptBy(List.of(at(6, 4, 3), at(3, 4, 3)), plain).seams());
    assertEquals(
        Set.of(new Position(3, 4, 2), new Position(3, 4, 7)),
        sweptBy(List.of(at(3, 4, 3), at(3, 4, 6)), plain).seams());
    assertEquals(
        Set.of(new Position(3, 4, 7), new Position(3, 4, 2)),
        sweptBy(List.of(at(3, 4, 6), at(3, 4, 3)), plain).seams());
    // A segment that is not along an axis faces the way `|dx| >= |dz|` says.
    assertEquals(
        Set.of(new Position(2, 4, 3), new Position(7, 4, 5)),
        sweptBy(List.of(at(3, 4, 3), at(6, 4, 5)), plain).seams());
  }

  @Test
  void aSweepsSeamCellsAreMovedBySectionAndTakenFromTheFirstAndLastSegments() {
    var raised = new Section(2, 1, DIRT_PART);

    // East then south. The first end's segment faces east, whose right is south, so
    // across 2 is two cells south, and the last end's faces south, whose right is west.
    assertEquals(
        Set.of(new Position(2, 5, 5), new Position(4, 5, 7)),
        sweptBy(List.of(at(3, 4, 3), at(6, 4, 3), at(6, 4, 6)), raised).seams());
    // One seam cell for each section at each end.
    assertEquals(
        Set.of(
            new Position(2, 4, 3),
            new Position(7, 4, 3),
            new Position(2, 5, 5),
            new Position(7, 5, 5)),
        sweptBy(List.of(at(3, 4, 3), at(6, 4, 3)), new Section(0, 0, STONE_PART), raised).seams());
  }

  @Test
  void aSweepsSeamCellOutsideTheBoundsIsNotAmongTheSeamCellsAndIsNoted() {
    var plain = new Section(0, 0, STONE_PART);

    // The cell west of the first end is outside the bounds.
    Lowered.Composed outside = sweptBy(List.of(at(0, 4, 3), at(3, 4, 3)), plain);

    assertEquals(Set.of(new Position(4, 4, 3)), outside.seams());
    assertTrue(outside.seamOutside());
    assertTrue(!sweptBy(List.of(at(3, 4, 3), at(6, 4, 3)), plain).seamOutside());
    // A sweep with no section reaches no cell and has no seam cell.
    assertEquals(Set.of(), sweptBy(List.of(at(3, 4, 3), at(6, 4, 3))).seams());
  }

  @Test
  void anElementsSweepsKeepTheSeamsOfEachOtherSweepAndNoteAnyOutsideTheBounds() {
    var plain = new Section(0, 0, STONE_PART);

    // The first sweep has a seam cell west of the bounds, and the second has both seams inside.
    var two =
        assertInstanceOf(
            Lowered.Composed.class,
            lowerOne(
                new Form.Sweep(List.of(at(0, 4, 3), at(3, 4, 3)), List.of(plain)),
                new Form.Sweep(List.of(at(3, 4, 5), at(6, 4, 5)), List.of(plain))));

    assertEquals(
        Set.of(new Position(4, 4, 3), new Position(2, 4, 5), new Position(7, 4, 5)), two.seams());
    assertTrue(two.seamOutside());
  }

  @Test
  void aSweepOrAStampThatReachesPastTheBoundsOrALongIsOutside() {
    var sweep =
        new Form.Sweep(List.of(at(0, 4, 0), at(40, 4, 0)), List.of(new Section(0, 0, STONE_PART)));
    var whole =
        new Form.Sweep(
            List.of(at(Long.MIN_VALUE, 4, 0), at(Long.MAX_VALUE, 4, 0)),
            List.of(new Section(0, 0, STONE_PART)));
    var stamp =
        new Form.Stamp(
            at(Long.MAX_VALUE, 4, 0),
            0,
            Map.of(new Position(0, 0, 0), STONE_PART, new Position(1, 0, 0), STONE_PART));

    // A sweep contributes to no cell, and a stamp's part past a `long` is outside.
    for (Form form : List.of(sweep, whole, stamp)) {
      var lowered = assertInstanceOf(Lowered.Composed.class, lowerOne(form));

      assertTrue(lowered.outside());
      assertEquals(Map.of(), lowered.cells());
    }
  }

  // A section past the greatest offset a band takes refuses the sweep before its line is laid,
  // whether that line would reach past the bounds or past a `long`.
  @Test
  void aSegmentedSweepWithASectionPastTheBoundOfABandIsUnfit() {
    for (long across : List.of(Long.MIN_VALUE, -(1L << 25) - 1, (1L << 25) + 1)) {
      var sweep =
          new Form.Sweep(
              List.of(at(0, 4, 0), at(4, 4, 0)),
              List.of(new Section(0, 0, STONE_PART), new Section(across, 0, STONE_PART)));

      var lowered = assertInstanceOf(Lowered.Unresolved.class, lowerOne(sweep));

      assertEquals(Set.of(Cause.UNFIT_PATH), lowered.causes(), "at " + across);
    }

    var atTheBound =
        new Form.Sweep(
            List.of(at(0, 4, 0), at(4, 4, 0)), List.of(new Section(1L << 25, 0, STONE_PART)));
    assertTrue(assertInstanceOf(Lowered.Composed.class, lowerOne(atTheBound)).outside());
  }

  @Test
  void aColumnsFillsEachColumnDownToTheGroundOfTheStoredSnapshot() {
    Part fill = Part.of(BODY, "a", DIRT);
    var columns = new Form.Columns(box(0, 0, 0, 1, 4, 0), fill, List.of());
    var passing = new Form.Columns(box(0, 0, 2, 0, 4, 2), fill, List.of("minecraft:stone"));

    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Solid(box(0, 3, 0, 1, 3, 0), STONE_PART)),
                "b",
                List.of(columns, passing)));

    // Down to the stone at y 1, leaving it out, whatever `a` sets;
    // and down to the box's bottom when the read passes stone.
    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    for (long y = 2; y <= 4; y++) {
      expected.put(new Position(0, y, 0), "minecraft:dirt");
      expected.put(new Position(1, y, 0), "minecraft:dirt");
    }
    for (long y = 0; y <= 4; y++) {
      expected.put(new Position(0, y, 2), "minecraft:dirt");
    }

    assertEquals(expected, blocks(lowered.get("b")));
    // A column of a chunk the snapshot holds no cells of.
    assertEquals(
        Set.of(Cause.UNKNOWN_GROUND),
        causes(lowerOne(new Form.Columns(box(20, 0, 0, 20, 4, 0), fill, List.of()))));
  }

  @Test
  void aRemovalClearsTheListedBlocksAndEveryCellWithNoContent() {
    Map<Position, String> cleared =
        blocks(
            lowerOne(
                new Form.Removal(box(0, 0, 0, 0, 2, 0), List.of("minecraft:stone")),
                new Form.Removal(box(16, 0, 0, 16, 0, 0), List.of())));

    assertEquals(
        Map.of(
            new Position(0, 0, 0), "minecraft:air",
            new Position(0, 1, 0), "minecraft:air",
            new Position(16, 0, 0), "minecraft:air"),
        cleared);
  }

  // A solid and a removal whose boxes, 2 by 3 by 2, reach the greatest y a `long` holds inside the
  // bounds each give their 12 cells: the walk of a box ends at its top instead of wrapping. A
  // removal clears the cells the snapshot does not hold, which none of these is.
  @Test
  void aSolidOrARemovalWhoseBoxReachesTheGreatestYEnds() {
    long top = Long.MAX_VALUE;
    var bounds = new Box(new Position(0, top - 4, 0), new Position(3, top, 3));
    var reaching = new Box(new Position(0, top - 2, 0), new Position(1, top, 1));
    Map<String, List<Form>> forms =
        Map.of(
            "solid", List.of(new Form.Solid(reaching, STONE_PART)),
            "removal", List.of(new Form.Removal(reaching, List.of("minecraft:stone"))));

    Lowered solidElement =
        assertTimeoutPreemptively(
            Duration.ofSeconds(30), () -> lower(bounds, List.of(), forms).get("solid"));
    Lowered removalElement =
        assertTimeoutPreemptively(
            Duration.ofSeconds(30), () -> lower(bounds, List.of(), forms).get("removal"));

    Map<Position, String> solid = blocks(solidElement);
    Map<Position, String> removal = blocks(removalElement);
    assertEquals(12, solid.size());
    assertEquals(Set.of("minecraft:stone"), Set.copyOf(solid.values()));
    assertTrue(solid.containsKey(new Position(1, top, 1)));
    assertEquals(solid.keySet(), removal.keySet());
    assertEquals(Set.of("minecraft:air"), Set.copyOf(removal.values()));
  }

  @Test
  void aColumnsOrARemovalWhoseBoxReachesPastTheBoundsSetsNoCell() {
    var huge = box(Long.MIN_VALUE, 0, 0, Long.MAX_VALUE, 0, 0);

    for (Form form :
        List.of(
            new Form.Columns(huge, STONE_PART, List.of()),
            new Form.Removal(huge, List.of("minecraft:stone")))) {
      var lowered = assertInstanceOf(Lowered.Composed.class, lowerOne(form));

      assertTrue(lowered.outside());
      assertEquals(Map.of(), lowered.cells());
    }
  }

  @Test
  void aGroundReadThatAnotherElementChangesDependsOnItAndReadsWhatItSets() {
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(mark("top", below(at(0, 9, 0)))),
                "b",
                List.of(new Form.Solid(box(0, 2, 0, 0, 3, 0), STONE_PART)),
                "c",
                List.of(stamp(named("a", "top"), 0, DIRT_PART))));

    // `a` comes after `b`, so its ground is the stone
    // `b` sets, and `c` is placed on it.
    assertEquals(Map.of(new Position(0, 3, 0), "minecraft:dirt"), blocks(lowered.get("c")));
  }

  @Test
  void aReadThatPassesTheSnapshotsStoneStillDependsOnTheElementThatSetsGround() {
    // Over the snapshot alone `a`'s read passes the stone and finds no ground, but it read the
    // cell `b` sets to dirt, so `a` depends on `b` and stands on that dirt, and `c`, which stamps
    // from `a`'s mark, is placed beside it.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(mark("top", below(at(0, 9, 0), "minecraft:stone"))),
                "b",
                List.of(new Form.Solid(box(0, 5, 0, 0, 5, 0), DIRT_PART)),
                "c",
                List.of(
                    new Form.Stamp(
                        named("a", "top"), 0, Map.of(new Position(1, 0, 0), STONE_PART)))));

    assertEquals(Map.of(new Position(1, 5, 0), "minecraft:stone"), blocks(lowered.get("c")));
  }

  @Test
  void aCellSetToGroundWhereTheSnapshotHasGroundGivesNoDependency() {
    // `p` reads down to the stone at y 1, which `q` sets to dirt. Both are ground for the read, so
    // `p` does not depend on `q`, and `q`, which names `p`'s mark, is in no cycle.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "p",
                List.of(mark("m", below(at(7, 9, 7)))),
                "q",
                List.of(
                    new Form.Solid(box(7, 1, 7, 7, 1, 7), DIRT_PART),
                    new Form.Stamp(
                        named("p", "m"), 0, Map.of(new Position(1, 0, 0), STONE_PART)))));

    assertEquals(
        Map.of(new Position(7, 1, 7), "minecraft:dirt", new Position(8, 1, 7), "minecraft:stone"),
        blocks(lowered.get("q")));
  }

  @Test
  void aGroundReadTakesWhatEachElementItDependsOnThroughOthersSets() {
    // `c`'s candidate read stops at the stone at y 1, which `b` clears, so `c` depends on `b`, and
    // through `b`'s mark on `a`, which clears the stone at y 0 below it.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0)), mark("m", at(0, 6, 0))),
                "b",
                List.of(
                    new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone")),
                    mark("n", named("a", "m"))),
                "c",
                List.of(stamp(below(at(0, 9, 0)), 0, DIRT_PART))));

    // The read takes both clears and reaches below the snapshot.
    assertEquals(Set.of(Cause.NO_GROUND), causes(lowered.get("c")));
  }

  @Test
  void anElementWhoseCandidateResolutionHasAFindingHasNoCandidateCells() {
    Part rail = Part.of(BODY, "a", new BlockState("minecraft:rail", Map.of()));

    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "e",
                List.of(
                    new Form.Solid(box(0, 4, 0, 0, 4, 0), STONE_PART), stamp(at(5, 4, 0), 1, rail)),
                "l",
                List.of(stamp(below(at(0, 9, 0)), 0, DIRT_PART))));

    // `l` does not depend on `e`, whose stone its read passes over, and the unseen ground check
    // counts no cell of an element that is not settled.
    assertEquals(Set.of(Cause.UNDECLARED_DIRECTION), causes(lowered.get("e")));
    assertEquals(Map.of(new Position(0, 1, 0), "minecraft:dirt"), blocks(lowered.get("l")));
  }

  @Test
  void aReadThatReachesACellAnElementItDoesNotDependOnChangesHasUnseenGround() {
    // `c`'s candidate read stops at the stone at y 1, which `a` removes, so `c` depends on `a`, and
    // its read then takes the stone at y 0, which `b` clears.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
                "b",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
                "c",
                List.of(mark("m", below(at(0, 9, 0)))),
                "d",
                List.of(
                    new Form.Stamp(
                        named("c", "m"), 0, Map.of(new Position(3, 0, 0), STONE_PART)))));

    // `c` has unseen ground, and `d`, which depends on `c`, gets `dependency` alone.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("d")));
    assertEquals(Map.of(new Position(0, 1, 0), "minecraft:air"), blocks(lowered.get("a")));
    assertEquals(Map.of(new Position(0, 0, 0), "minecraft:air"), blocks(lowered.get("b")));
  }

  @Test
  void anElementWhoseReadHasUnseenGroundAndWhoseDependencyDoesGetsOnlyDependency() {
    // `c` is as above. `d` depends on `c`, and its own read stops at the stone at y 1, which `e`
    // removes, so `d` depends on `e`, and then takes the stone at y 0, which `f` clears.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
                "b",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
                "c",
                List.of(mark("m", below(at(0, 9, 0)))),
                "e",
                List.of(new Form.Removal(box(5, 1, 0, 5, 1, 0), List.of("minecraft:stone"))),
                "f",
                List.of(new Form.Clear(box(5, 0, 0, 5, 0, 0))),
                "d",
                List.of(
                    mark("n", below(at(5, 9, 0))),
                    new Form.Stamp(
                        named("c", "m"), 0, Map.of(new Position(3, 0, 0), STONE_PART)))));

    // `d` would have unseen ground itself, and gets `dependency` alone.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("d")));
  }

  @Test
  void anElementThatDependsOnOneWithADependencyFindingGetsDependencyToo() {
    // `c` has unseen ground as above. `d` marks `c`'s mark and `g` marks `d`'s.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
                "b",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
                "c",
                List.of(mark("m", below(at(0, 9, 0)))),
                "d",
                List.of(mark("k", named("c", "m"))),
                "g",
                List.of(mark("z", named("d", "k")))));

    // `g` depends on `c` through `d`.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("d")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("g")));
  }

  @Test
  void aReadIsNotUnseenForTheCellsOfItsOwnElementOrOfOneItDependsOn() {
    // `s` sets stone on a cell its read passes. `e` depends on `p` and `q`, which set one cell to
    // air and to stone, and its read takes the stone of `q`, resolved last, which takes the cell.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "s",
                List.of(
                    new Form.Stamp(
                        below(at(4, 9, 0)), 0, Map.of(new Position(0, 3, 0), STONE_PART))),
                "p",
                List.of(new Form.Clear(box(6, 5, 0, 6, 5, 0)), mark("m", at(6, 5, 0))),
                "q",
                List.of(new Form.Solid(box(6, 5, 0, 6, 5, 0), STONE_PART), mark("m", at(6, 5, 0))),
                "e",
                List.of(
                    mark("top", below(at(6, 9, 0))),
                    mark("p", named("p", "m")),
                    mark("q", named("q", "m")))));

    assertEquals(Map.of(new Position(4, 4, 0), "minecraft:stone"), blocks(lowered.get("s")));
    assertEquals(Map.of(), blocks(lowered.get("e")));
  }

  @Test
  void aReadThatTookTheAirOfADependencyIsUnseenWhenAnotherDependencyTakesTheCellWithStone() {
    // The same, but `p` sets stone and `q` air: the read takes the air of `q`, resolved last, and
    // the stone of `p` takes the cell, so the read stands on ground that is not there.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "p",
                List.of(new Form.Solid(box(6, 5, 0, 6, 5, 0), STONE_PART), mark("m", at(6, 5, 0))),
                "q",
                List.of(new Form.Clear(box(6, 5, 0, 6, 5, 0)), mark("m", at(6, 5, 0))),
                "e",
                List.of(
                    mark("top", below(at(6, 9, 0))),
                    mark("p", named("p", "m")),
                    mark("q", named("q", "m")))));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("e")));
  }

  @Test
  void aReadThatReachesACellACellsElementChangesHasUnseenGround() {
    var cap =
        new Site.Element(
            "cap",
            new Place.Position("site.ae", 2, 7),
            new Box(new Position(0, 5, 0), new Position(0, 5, 0)),
            "minecraft:stone",
            false);
    var floor =
        new Site.Element(
            "floor",
            new Place.Position("site.ae", 3, 7),
            new Box(new Position(2, 1, 0), new Position(2, 1, 0)),
            "minecraft:dirt",
            false);

    Map<String, Lowered> lowered =
        lower(
            List.of(cap, floor),
            Map.of(
                "c",
                List.of(stamp(below(at(0, 9, 0)), 0, DIRT_PART)),
                "f",
                List.of(
                    new Form.Stamp(
                        below(at(2, 9, 0)), 0, Map.of(new Position(0, 1, 0), STONE_PART)))));

    // `c`'s read passes the cap's cell, which the cap sets to stone; the floor sets
    // the stone `f`'s read takes to dirt, which is ground too.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Map.of(new Position(2, 2, 0), "minecraft:stone"), blocks(lowered.get("f")));
  }

  @Test
  void elementsInACycleAndThoseThatDependOnThemCannotBeLowered() {
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(mark("m", at(0, 4, 0)), stamp(named("b", "m"), 0, STONE_PART)),
                "b",
                List.of(mark("m", at(1, 4, 0)), stamp(named("a", "m"), 0, STONE_PART)),
                "s",
                List.of(mark("m", named("s", "m"))),
                "g",
                List.of(mark("m", below(at(9, 9, 9)))),
                "h",
                List.of(
                    new Form.Stamp(named("g", "m"), 0, Map.of(new Position(0, 1, 0), STONE_PART))),
                "t",
                List.of(
                    stamp(named("a", "m"), 0, STONE_PART),
                    stamp(named("nobody", "m"), 0, STONE_PART)),
                "u",
                List.of(stamp(named("r", "m"), 0, STONE_PART)),
                "w",
                List.of(new Form.Solid(box(3, 4, 3, 3, 4, 3), STONE_PART))),
            "r");

    // A cycle of named anchors, an element that names itself, and a cycle through a
    // ground read that `h`'s candidate cell changes.
    for (String name : List.of("a", "b", "s", "g", "h")) {
      assertEquals(Set.of(Cause.CYCLE), causes(lowered.get(name)), name);
    }
    // `r` is refused, and `t` gets no other cause.
    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("r")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("t")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("u")));
    // The others are still resolved.
    assertEquals(Map.of(new Position(3, 4, 3), "minecraft:stone"), blocks(lowered.get("w")));
  }

  @Test
  void anElementInACycleKeepsCycleWhenAnElementItNamesLaterGetsUnseenGround() {
    // `c` is settled and then has unseen ground, as in the test above. `k` names itself, so it is
    // in a cycle, and it names `c` too.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
                "b",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
                "c",
                List.of(mark("m", below(at(0, 9, 0)))),
                "k",
                List.of(mark("m", named("k", "m")), mark("n", named("c", "m")))));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.CYCLE), causes(lowered.get("k")));
  }

  @Test
  void anElementWithACauseOfItsOwnGetsDependencyWhenAnElementItNamesLaterGetsUnseenGround() {
    // `c` is settled and then has unseen ground, as above. `z` names `c`, and then a mark `c` does
    // not have, so `z` settles with a cause of its own.
    Map<String, Lowered> lowered =
        lower(
            Map.of(
                "a",
                List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
                "b",
                List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
                "c",
                List.of(mark("m", below(at(0, 9, 0)))),
                "z",
                List.of(mark("n", named("c", "m")), stamp(named("c", "none"), 0, STONE_PART))));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("z")));
  }
}
