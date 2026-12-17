package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what an `owns` block does to the output of an element: the parts under a role it does not
/// list are dropped before they contribute to a cell, the ranking runs over what is left, a facet
/// still reads what the publisher lowers to, and a ground read sees only the cells an element sets.
class OwnsTest {
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role EDGE =
      new Role(new RoleName("shapes:edge"), SpatialClass.EDGE, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final Part STONE_BODY = Part.of(BODY, "a", STONE);
  private static final Part DIRT_EDGE = Part.of(EDGE, "a", DIRT);
  private static final Set<String> BODY_ONLY = Set.of(BODY.name().text());
  private static final Set<String> EDGE_ONLY = Set.of(EDGE.name().text());

  /// The cells of two chunks side by side, 16 layers from y 0.
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));

  /// A snapshot whose chunk at the origin is stone in layers 0 and 1 and air above.
  private static final StoredSnapshot SNAPSHOT =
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

  // An element kind of a component that registered `BODY` and `EDGE`.
  private static Registration kind(
      String name, List<Member> members, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(EDGE.name().text(), EDGE);

    return new Registration(
        name, COMPONENT, members, List.of(), reads, new Lowers.Forms(lowerer), roles);
  }

  // A kind with no member whose elements all lower to the forms given.
  private static Registration slab(Form... forms) {
    return kind("slab", List.of(), List.of(), element -> List.of(forms));
  }

  private static Site.Extension element(
      String name, String kind, Map<String, Site.MemberValue> on) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, on, Map.of());
  }

  // What each element lowers to, by name, in a site whose `owns` blocks list the roles given.
  private static Map<String, Lowered> lower(
      Map<String, Set<String>> owns, List<Site.Extension> elements, Registration... kinds) {
    var site =
        new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of(), owns);

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(kinds), SNAPSHOT, PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  // What the one element `slab` lowers to, when it owns the roles given, or every role.
  private static Lowered slabOwning(Set<String> roles, Form... forms) {
    Map<String, Set<String>> owns = roles == null ? Map.of() : Map.of("slab", roles);

    return lower(owns, List.of(element("slab", "slab", Map.of())), slab(forms)).get("slab");
  }

  // The cells an element sets, by the block of each.
  private static Map<Position, String> blocks(Lowered lowered) {
    var blocks = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    assertInstanceOf(Lowered.Composed.class, lowered)
        .cells()
        .forEach((at, cell) -> blocks.put(at, cell.block()));

    return blocks;
  }

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  private static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  @Test
  void aSolidOrAColumnsUnderAnUnownedRoleContributesNothing() {
    Form[] forms = {
      new Form.Solid(box(0, 5, 0, 1, 5, 0), STONE_BODY),
      new Form.Solid(box(4, 5, 0, 4, 5, 0), DIRT_EDGE),
      new Form.Columns(box(8, 5, 8, 8, 5, 8), DIRT_EDGE, List.of())
    };

    // The edge parts are dropped whole, the stone one is kept.
    assertEquals(
        Map.of(new Position(0, 5, 0), "minecraft:stone", new Position(1, 5, 0), "minecraft:stone"),
        blocks(slabOwning(BODY_ONLY, forms)));
    assertEquals(
        Map.of(
            new Position(4, 5, 0), "minecraft:dirt",
            new Position(8, 5, 8), "minecraft:dirt"),
        blocks(slabOwning(EDGE_ONLY, forms)));
    // An element with no `owns` block sets every cell.
    assertEquals(4, blocks(slabOwning(null, forms)).size());
  }

  @Test
  void aCellsAStampAndASweepKeepOnlyTheirOwnedParts() {
    var cells =
        new Form.Cells(Map.of(new Position(2, 5, 0), STONE_BODY, new Position(3, 5, 0), DIRT_EDGE));
    var stamp =
        new Form.Stamp(
            at(10, 5, 0),
            0,
            Map.of(new Position(0, 0, 0), STONE_BODY, new Position(1, 0, 0), DIRT_EDGE));
    var sweep =
        new Form.Sweep(
            List.of(at(0, 7, 0), at(2, 7, 0)),
            List.of(new Section(0, 0, STONE_BODY), new Section(0, 1, DIRT_EDGE)));

    Lowered owned = slabOwning(BODY_ONLY, cells, stamp, sweep);

    // The dropped parts of each form are left out of it, and no cell is set for
    // them.
    var expected = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    expected.put(new Position(2, 5, 0), "minecraft:stone");
    expected.put(new Position(10, 5, 0), "minecraft:stone");
    for (int x = 0; x <= 2; x++) {
      expected.put(new Position(x, 7, 0), "minecraft:stone");
    }

    assertEquals(expected, blocks(owned));
  }

  @Test
  void theRankingRunsOverWhatIsLeftAndAClearIsNeverDropped() {
    Form[] forms = {
      new Form.Solid(box(0, 5, 0, 0, 5, 0), STONE_BODY),
      new Form.Solid(box(0, 5, 0, 0, 5, 0), DIRT_EDGE),
      new Form.Solid(box(1, 5, 0, 1, 5, 0), DIRT_EDGE),
      new Form.Clear(box(1, 5, 0, 1, 5, 0))
    };

    // The edge outranks the body in the first cell until it is
    // dropped, and in the second it outranks the clear until it is, when the clear is what is left.
    assertEquals(
        Map.of(new Position(0, 5, 0), "minecraft:dirt", new Position(1, 5, 0), "minecraft:dirt"),
        blocks(slabOwning(null, forms)));
    assertEquals(
        Map.of(new Position(0, 5, 0), "minecraft:stone", new Position(1, 5, 0), "minecraft:air"),
        blocks(slabOwning(BODY_ONLY, forms)));
  }

  @Test
  void aDropLeavesTheAnchorsOfAFormAsTheyWere() {
    var lonely =
        new Form.Stamp(
            new Anchor.Named(new Name("nobody"), new Name("top")),
            0,
            Map.of(new Position(0, 0, 0), DIRT_EDGE));

    Lowered owned = slabOwning(BODY_ONLY, lonely);

    // The stamp has no part left and its anchor still names no mark.
    assertEquals(
        Set.of(Cause.UNKNOWN_ANCHOR), assertInstanceOf(Lowered.Unresolved.class, owned).causes());
  }

  @Test
  void aFacetStillReadsWhatAPublisherLowersToWhateverItOwns() {
    var on = Map.<String, Site.MemberValue>of("on", new Site.MemberValue.ElementValue("plinth"));
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(),
            element -> List.of(new Form.Solid(box(0, 5, 0, 0, 5, 0), STONE_BODY)));
    var statue =
        kind(
            "statue",
            List.of(new Member(new Name("on"), Member.Type.ELEMENT)),
            List.of(new Read.OfFacet(new Name("on"), BODY.name())),
            element -> {
              Facet body = element.facet(new Name("on"), BODY.name());

              return List.of(
                  new Form.Solid(
                      box(1, body.isEmpty() ? 9 : 5, 0, 1, body.isEmpty() ? 9 : 5, 0), STONE_BODY));
            });
    var elements = List.of(element("plinth", "plinth", Map.of()), element("statue", "statue", on));

    Map<String, Lowered> lowered = lower(Map.of("plinth", EDGE_ONLY), elements, plinth, statue);

    // The publisher sets no cell, and the facet holds its cell all the same, so the
    // reader's cell is at y 5 and its facet is not unsettled.
    assertEquals(Map.of(), blocks(lowered.get("plinth")));
    assertEquals(Map.of(new Position(1, 5, 0), "minecraft:stone"), blocks(lowered.get("statue")));
  }

  @Test
  void aGroundReadSeesOnlyTheCellsAnElementSets() {
    var tower =
        kind(
            "tower",
            List.of(),
            List.of(),
            e -> List.of(new Form.Solid(box(3, 3, 3, 3, 3, 3), STONE_BODY)));
    var lamp =
        kind(
            "lamp",
            List.of(),
            List.of(),
            e ->
                List.of(
                    new Form.Stamp(
                        new Anchor.GroundBelow(at(3, 6, 3), List.of()),
                        0,
                        Map.of(new Position(0, 1, 0), DIRT_EDGE))));
    var elements = List.of(element("lamp", "lamp", Map.of()), element("tower", "tower", Map.of()));

    Map<String, Lowered> every = lower(Map.of(), elements, tower, lamp);
    Map<String, Lowered> owned = lower(Map.of("tower", EDGE_ONLY), elements, tower, lamp);

    // The lamp stands on the tower's stone, until the tower owns no body, when it
    // stands on the stored ground and the tower sets no cell.
    assertEquals(Map.of(new Position(3, 4, 3), "minecraft:dirt"), blocks(every.get("lamp")));
    assertEquals(Map.of(new Position(3, 2, 3), "minecraft:dirt"), blocks(owned.get("lamp")));
    assertEquals(Map.of(), blocks(owned.get("tower")));
  }

  @Test
  void aSiteSaysWhichRolesAndWhichCellsElementsAnOwnsBlockLeavesToTheElement() {
    var wall =
        new Site.Element(
            "wall", new Place.Position("a.ae", 1, 7), BOUNDS, "minecraft:stone", false);
    var floor =
        new Site.Element(
            "floor", new Place.Position("a.ae", 5, 7), BOUNDS, "minecraft:stone", false);
    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(floor, wall),
            List.of(),
            List.of(),
            List.of(),
            Map.of("wall", BODY_ONLY, "floor", Set.of("core:base")));

    // `wall` lists no `core:base`, so it sets nothing, and `floor` does.
    assertEquals(List.of(floor), site.setting());
    assertTrue(site.owns("floor", "core:base"));
    assertFalse(site.owns("wall", "core:base"));
    assertTrue(site.owns("wall", BODY.name().text()));
    assertTrue(site.owns("anything", "core:base"));
  }
}
