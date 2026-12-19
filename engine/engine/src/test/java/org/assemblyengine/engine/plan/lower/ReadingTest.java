package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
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
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the features, facets and reads: the order the engine lowers elements in once some read
/// others, what a read gives, and the findings a read adds.
class ReadingTest {
  private static final long INVALID_SOLVED_PLINTH_LEVEL = 4;
  private static final String COMPONENT = "fixture.shapes";
  private static final Role BODY =
      new Role(new RoleName("shapes:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role EDGE =
      new Role(new RoleName("shapes:edge"), SpatialClass.EDGE, Scope.UNSCOPED);
  private static final Role GROUND =
      new Role(new RoleName("shapes:ground"), SpatialClass.EARTH, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState GRASS = new BlockState("minecraft:grass_block", Map.of());
  private static final Part STONE_PART = Part.of(BODY, "a", STONE);

  private static final Name ON_NAME = new Name("on");
  private static final Name HEIGHT_NAME = new Name("height");
  private static final Name LEVEL_NAME = new Name("level");
  private static final Member ON = new Member(ON_NAME, Member.Type.ELEMENT);
  private static final Member HEIGHT = new Member(HEIGHT_NAME, Member.Type.INTEGER);
  private static final Member LEVEL = new Member(LEVEL_NAME, Member.Type.INTEGER);
  private static final Read LEVEL_OF_ON = new Read.OfFeature(ON_NAME, LEVEL_NAME);
  private static final Read BODY_OF_ON = new Read.OfFacet(ON_NAME, BODY.name());
  private static final Read GROUND_OF_ON = new Read.OfFacet(ON_NAME, GROUND.name());

  /// The cells of two chunks side by side, 16 layers from y 0.
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));

  /// A snapshot whose chunk at the origin is stone in layers 0 and 1 and air above, and whose chunk
  /// to the east holds no cells.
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

  /// The names of the elements whose lowerer the engine called, in the order it called them.
  private final List<String> called = new ArrayList<>();

  // An element kind of a component that registered `BODY`, `EDGE` and `GROUND`, whose lowerer
  // notes each call.
  private Registration kind(
      String name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    for (Role role : List.of(BODY, EDGE, GROUND)) {
      roles.put(role.name().text(), role);
    }

    Lowerer noting =
        element -> {
          called.add(element.name().text());
          return lowerer.lower(element);
        };

    return new Registration(
        name, COMPONENT, members, features, reads, new Lowers.Forms(noting), roles);
  }

  // A kind with no member, feature or read, whose lowerer gives each element the forms the map
  // gives it.
  private Registration slab(Map<String, List<Form>> forms) {
    return kind(
        "slab", List.of(), List.of(), List.of(), element -> forms.get(element.name().text()));
  }

  // An extension element of the kind, whose `on` names the element given.
  private static Site.Extension element(String name, String kind, String on) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        kind,
        Map.of("on", new Site.MemberValue.ElementValue(on), "height", height(4)),
        Map.of());
  }

  // An extension element of the kind, with no member.
  private static Site.Extension element(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  private static Site.MemberValue height(long value) {
    return new Site.MemberValue.IntegerValue(value);
  }

  // What each element lowers to, by name, of elements given in code point order of their names,
  // as a site gives them.
  private static Map<String, Lowered> lower(List<Site.Extension> elements, Registration... kinds) {
    return lower(List.of(), elements, kinds);
  }

  // The same, beside the `cells` elements given.
  private static Map<String, Lowered> lower(
      List<Site.Element> cells, List<Site.Extension> elements, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, cells, elements, List.of(), List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(kinds), SNAPSHOT, PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  /// Lowers with solved-data failures supplied by planner preflight.
  private static Map<String, Lowered> lowerWithSolvedFailures(
      List<Site.Extension> elements, Map<String, Cause> failures, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());
    var inputs =
        new Lowering.Inputs(site, SNAPSHOT, PlanData.registry(), Map.of(), Map.of(), Map.of());
    var lowered = new TreeMap<String, Lowered>();
    Lowering.lower(List.of(kinds), inputs, failures)
        .forEach(element -> lowered.put(element.element().name(), element));
    return lowered;
  }

  @Test
  void invalidSolvedDataSkipsThePublisherAndRefusesItsDependent() {
    var statue = kind("statue", List.of(ON), List.of(), List.of(LEVEL_OF_ON), _ -> List.of());
    var lowered =
        lowerWithSolvedFailures(
            List.of(element("a", "statue", "m"), element("m", "plinth")),
            Map.of("m", Cause.INVALID),
            plinth(INVALID_SOLVED_PLINTH_LEVEL),
            statue);
    assertEquals(Set.of(Cause.INVALID), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
    assertEquals(List.of(), called);
  }

  @Test
  void solvedFailureCoexistsWithUnknownReadAndCycle() {
    var relay = kind("relay", List.of(ON), List.of(LEVEL), List.of(LEVEL_OF_ON), _ -> List.of());
    var lowered =
        lowerWithSolvedFailures(
            List.of(
                element("a", "relay", "missing"),
                element("p", "relay", "q"),
                element("q", "relay", "p"),
                element("t", "relay", "p")),
            Map.of("a", Cause.INVALID, "p", Cause.STALE),
            relay);
    assertEquals(Set.of(Cause.INVALID, Cause.UNKNOWN_READ), causes(lowered.get("a")));
    assertEquals(Set.of(Cause.STALE, Cause.CYCLE), causes(lowered.get("p")));
    assertEquals(Set.of(Cause.CYCLE), causes(lowered.get("q")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("t")));
    assertEquals(List.of(), called);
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

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  private static Form solid(long x0, long y, long x1, Part part) {
    return new Form.Solid(box(x0, y, 0, x1, y, 0), part);
  }

  private static Form level(long value) {
    return new Form.Feature(LEVEL_NAME, new Value.OfInteger(value));
  }

  // A kind that publishes `level` and sets one stone cell at x 0 under it.
  private Registration plinth(long level) {
    return kind(
        "plinth",
        List.of(),
        List.of(LEVEL),
        List.of(),
        element -> List.of(solid(0, 0, 0, STONE_PART), level(level)));
  }

  @Test
  void aReaderIsLoweredOnceItsPublishersAreAndGetsTheFeatureTheyGave() {
    var read = new ArrayList<Object>();
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(LEVEL_OF_ON),
            element -> {
              read.add(element.element(ON_NAME).text());
              Value level = element.feature(ON_NAME, LEVEL_NAME);
              read.add(level);
              long y = ((Value.OfInteger) level).integer();

              return List.of(solid(1, y, 1, STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "statue", "m"), element("m", "plinth"), element("z", "plinth")),
            plinth(4),
            statue);

    // `a` waits for `m`, then is the first ready element again.
    assertEquals(List.of("m", "a", "z"), called);
    assertEquals(List.of("m", new Value.OfInteger(4)), read);
    assertEquals(Map.of(new Position(1, 4, 0), "minecraft:stone"), blocks(lowered.get("a")));
    // The feature sets no cell.
    assertEquals(Map.of(new Position(0, 0, 0), "minecraft:stone"), blocks(lowered.get("m")));
  }

  @Test
  void aFeatureIsNoMark() {
    var slab =
        slab(
            Map.of(
                "s",
                List.of(
                    new Form.Stamp(
                        new Anchor.Named(new Name("m"), LEVEL_NAME),
                        0,
                        Map.of(new Position(0, 0, 0), STONE_PART)))));

    Map<String, Lowered> lowered =
        lower(List.of(element("m", "plinth"), element("s", "slab")), plinth(4), slab);

    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(lowered.get("s")));
  }

  @Test
  void aReadOfNoElementOrOfAFeatureThePublishersKindDoesNotDeclareIsUnknown() {
    var statue = kind("statue", List.of(ON), List.of(), List.of(LEVEL_OF_ON), _ -> List.of());
    var watcher = kind("watcher", List.of(ON), List.of(), List.of(BODY_OF_ON), _ -> List.of());

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "statue", "nobody"),
                element("b", "statue", "s"),
                element("c", "statue", "m"),
                element("e", "watcher", "a"),
                element("m", "plinth"),
                element("s", "slab"),
                element("x", "statue", "x")),
            plinth(4),
            statue,
            watcher,
            slab(Map.of("s", List.of())));

    // `x` reads itself, and gets no `cycle`, since it depends on no element.
    for (String name : List.of("a", "b", "x")) {
      assertEquals(Set.of(Cause.UNKNOWN_READ), causes(lowered.get(name)), name);
    }
    // `e` depends on `a`, whose lowerer is never called.
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("e")));
    assertEquals(List.of("m", "c", "s"), called);
    assertEquals(Map.of(), blocks(lowered.get("c")));
  }

  @Test
  void elementsInALoopOfReadsGetCycleAndNoLowererIsCalled() {
    var relay =
        kind(
            "relay",
            List.of(ON),
            List.of(LEVEL),
            List.of(LEVEL_OF_ON),
            element ->
                List.of(level(((Value.OfInteger) element.feature(ON_NAME, LEVEL_NAME)).integer())));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("p", "relay", "q"),
                element("q", "relay", "p"),
                element("s", "relay", "s"),
                element("t", "relay", "p")),
            relay);

    for (String name : List.of("p", "q", "s")) {
      assertEquals(Set.of(Cause.CYCLE), causes(lowered.get(name)), name);
    }

    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("t")));
    assertEquals(List.of(), called);
  }

  @Test
  void theReaderOfARefusedPublisherIsNotLoweredAndGetsDependency() {
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(LEVEL),
            List.of(),
            _ -> {
              throw new LoweringRefusal();
            });
    var statue = kind("statue", List.of(ON), List.of(), List.of(LEVEL_OF_ON), _ -> List.of());

    Map<String, Lowered> lowered =
        lower(List.of(element("a", "statue", "m"), element("m", "plinth")), plinth, statue);

    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
    assertEquals(List.of("m"), called);
  }

  @Test
  void theFacetReaderOfARefusedPublisherIsNotLoweredAndGetsDependency() {
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(),
            List.of(),
            _ -> {
              throw new LoweringRefusal();
            });
    var watcher = kind("watcher", List.of(ON), List.of(), List.of(BODY_OF_ON), _ -> List.of());
    var slab = slab(Map.of("z", List.of(solid(3, 2, 3, STONE_PART))));

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "watcher", "m"), element("m", "plinth"), element("z", "slab")),
            plinth,
            watcher,
            slab);

    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
    assertEquals(List.of("m", "z"), called);
    assertEquals(Map.of(new Position(3, 2, 0), "minecraft:stone"), blocks(lowered.get("z")));
  }

  @Test
  void aFacetIsThePublishersCellsUnderTheRoleWithTheirComposedContents() {
    var shed =
        slab(
            Map.of(
                "m",
                List.of(
                    solid(5, 4, 6, STONE_PART),
                    solid(6, 4, 6, Part.of(BODY, "b", GRASS)),
                    solid(7, 4, 7, Part.of(EDGE, "a", DIRT)))));
    var read = new ArrayList<Object>();
    var watcher =
        kind(
            "watcher",
            List.of(ON, HEIGHT),
            List.of(),
            List.of(BODY_OF_ON, GROUND_OF_ON),
            element -> {
              Facet body = element.facet(ON_NAME, BODY.name());
              read.add(body.sets(new Position(5, 4, 0)));
              read.add(body.sets(new Position(7, 4, 0)));
              read.add(body.content(new Position(5, 4, 0)));
              read.add(body.content(new Position(6, 4, 0)));
              read.add(body.isEmpty());
              read.add(body.bounds());

              Facet ground = element.facet(ON_NAME, GROUND.name());
              read.add(ground.isEmpty());
              read.add(thrown(ground::bounds));

              read.add(thrown(() -> body.content(new Position(7, 4, 0))));
              read.add(thrown(() -> body.sets(null)));
              read.add(thrown(() -> body.content(null)));

              return List.of(solid(0, 9, 0, STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(List.of(element("a", "watcher", "m"), element("m", "slab")), shed, watcher);

    // The edge cell is under another role, the cell of two
    // body parts holds the higher, and a content holds its block's default properties.
    assertEquals(
        List.of(
            true,
            false,
            STONE,
            new BlockState("minecraft:grass_block", Map.of("snowy", "false")),
            false,
            box(5, 4, 0, 6, 4, 0),
            true,
            IllegalStateException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            NullPointerException.class),
        read);
    assertEquals(List.of("m", "a"), called);
    assertEquals(Map.of(new Position(0, 9, 0), "minecraft:stone"), blocks(lowered.get("a")));
  }

  @Test
  void anElementGivesOnlyTheMembersAndReadsItsKindDeclares() {
    var read = new ArrayList<Object>();
    var watcher =
        kind(
            "watcher",
            List.of(ON, HEIGHT),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              read.add(thrown(() -> element.element(HEIGHT_NAME)));
              read.add(thrown(() -> element.element(new Name("depth"))));
              read.add(thrown(() -> element.element(null)));

              read.add(thrown(() -> element.feature(ON_NAME, LEVEL_NAME)));
              read.add(thrown(() -> element.feature(null, LEVEL_NAME)));
              read.add(thrown(() -> element.feature(ON_NAME, null)));

              read.add(thrown(() -> element.facet(ON_NAME, EDGE.name())));
              read.add(thrown(() -> element.facet(HEIGHT_NAME, BODY.name())));
              read.add(thrown(() -> element.facet(null, BODY.name())));
              read.add(thrown(() -> element.facet(ON_NAME, null)));

              return List.of();
            });

    lower(
        List.of(element("a", "watcher", "m"), element("m", "slab")),
        slab(Map.of("m", List.of())),
        watcher);

    assertEquals(
        List.of(
            IllegalArgumentException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            NullPointerException.class,
            IllegalArgumentException.class,
            IllegalArgumentException.class,
            NullPointerException.class,
            NullPointerException.class),
        read);
  }

  @Test
  void aReaderOfAFacetWaitsForTheElementsItsPublishersCandidateNames() {
    var forms =
        Map.of(
            "b",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.Named(new Name("c"), new Name("m")),
                    0,
                    Map.of(new Position(0, 0, 0), STONE_PART))),
            "c",
            List.<Form>of(new Form.Mark(new Name("m"), new Anchor.At(new Position(3, 5, 0)))));
    var watcher =
        kind(
            "watcher",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              assertTrue(element.facet(ON_NAME, BODY.name()).sets(new Position(3, 5, 0)));

              return List.of();
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "watcher", "b"), element("b", "slab"), element("c", "slab")),
            slab(forms),
            watcher);

    // `b`'s candidate needs the forms of `c`.
    assertEquals(List.of("b", "c", "a"), called);
    assertInstanceOf(Lowered.Composed.class, lowered.get("a"));
  }

  @Test
  void aReaderWhoseFacetTheResolutionDoesNotSetGetsUnsettledFacet() {
    // `a` stands on the ground below (0, 9, 0), which is the snapshot's stone at y 1 for its
    // candidate and the stone `b` sets at y 3 for its resolution.
    var forms =
        Map.of(
            "a",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), STONE_PART))),
            "b",
            List.of(solid(0, 2, 0, STONE_PART), solid(0, 3, 0, STONE_PART)),
            // `g`'s candidate reads a cell with no content, which `h` sets to stone.
            "g",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(20, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), STONE_PART))),
            "h",
            List.of(solid(20, 8, 20, STONE_PART)));
    var given = new ArrayList<Boolean>();
    var watcher =
        kind(
            "watcher",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              given.add(element.facet(ON_NAME, BODY.name()).sets(new Position(0, 2, 0)));

              return List.of(solid(9, 9, 9, STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "slab"),
                element("b", "slab"),
                element("g", "slab"),
                element("h", "slab"),
                element("r", "watcher", "a"),
                element("v", "watcher", "g"),
                element("w", "watcher", "r")),
            slab(forms),
            watcher);

    assertEquals(Map.of(new Position(0, 4, 0), "minecraft:stone"), blocks(lowered.get("a")));
    assertEquals(Map.of(new Position(20, 9, 0), "minecraft:stone"), blocks(lowered.get("g")));
    // `r` was given `a`'s candidate, and `v` was never lowered, since
    // `g`'s candidate has a cause that its resolution does not.
    assertEquals(List.of(true, false), given);
    assertEquals(List.of("a", "b", "g", "h", "r", "w"), called);
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("r")));
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("v")));
    // `w` was given `r`'s candidate, and depends on `r`.
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("w")));
  }

  @Test
  void aReaderOfAFacetTheResolutionDoesNotSetGetsUnsettledFacetWhateverItsOutput() {
    // `a` stands on the ground below (0, 9, 0), which is the snapshot's stone at y 1 for its
    // candidate and the stone `b` sets at y 3 for its resolution.
    var forms =
        Map.of(
            "a",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), STONE_PART))),
            "b",
            List.of(solid(0, 2, 0, STONE_PART), solid(0, 3, 0, STONE_PART)));
    Form top = new Form.Mark(new Name("top"), new Anchor.At(new Position(0, 0, 0)));
    var breaker =
        kind(
            "breaker",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              element.facet(ON_NAME, BODY.name());

              return List.of(top, top);
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "slab"), element("b", "slab"), element("r", "breaker", "a")),
            slab(forms),
            breaker);

    // `r` was given `a`'s candidate, and its output has two marks of one name.
    assertEquals(List.of("a", "b", "r"), called);
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("r")));
  }

  @Test
  void aReaderOfAFacetWhosePublisherHasUnseenGroundGetsDependency() {
    var forms = unseenGroundForms();
    var watcher =
        kind(
            "watcher",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              assertTrue(element.facet(ON_NAME, BODY.name()).sets(new Position(0, 2, 0)));

              return List.of(solid(9, 9, 9, STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "slab"),
                element("b", "slab"),
                element("c", "slab"),
                element("r", "watcher", "c")),
            slab(forms),
            watcher);

    // `c` reads ground another element changes, and `r`'s facet differs from the cells `c`'s
    // resolution sets but `r` depends on `c`.
    assertEquals(List.of("a", "b", "c", "r"), called);
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("r")));
  }

  // `c`'s candidate stands on the stone at y 1, which `a` removes, so its resolution stands on the
  // stone at y 0, which `b` clears, and `c` gets `unseen_ground`. `c` also gets the forms given.
  private static Map<String, List<Form>> unseenGroundForms(Form... withC) {
    var c = new ArrayList<Form>();
    c.add(
        new Form.Stamp(
            new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
            0,
            Map.of(new Position(0, 1, 0), STONE_PART)));
    c.addAll(List.of(withC));

    return Map.of(
        "a",
        List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
        "b",
        List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
        "c",
        c);
  }

  @Test
  void aRefusedReaderOfAPublisherThatGetsUnseenGroundGetsDependency() {
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              element.facet(ON_NAME, BODY.name());

              throw new LoweringRefusal();
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "slab"),
                element("b", "slab"),
                element("c", "slab"),
                element("r", "statue", "c")),
            slab(unseenGroundForms()),
            statue);

    // `r` refused, but `c` has a finding.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("r")));
  }

  @Test
  void aRefusedReaderOfAPublisherWhoseFacetSettledButGetsUnseenGroundGetsDependency() {
    // `c` stands a stone cell on the ground below (0, 9, 0), which is the snapshot's stone at y 1,
    // so the cell is at y 2 in its candidate and in its resolution, which no element's cells
    // change. The `cells` element `ash` sets a cell its read passed, at y 5, to stone.
    var ash =
        new Site.Element(
            "ash",
            new Place.Position("site.ae", 2, 7),
            new Box(new Position(0, 5, 0), new Position(0, 5, 0)),
            "minecraft:stone",
            false);
    var forms =
        Map.of(
            "c",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), STONE_PART))));
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              assertTrue(element.facet(ON_NAME, BODY.name()).sets(new Position(0, 2, 0)));

              throw new LoweringRefusal();
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(ash),
            List.of(element("c", "slab"), element("r", "statue", "c")),
            slab(forms),
            statue);

    // `c` reads ground another element changes, and for `r` the facet it was given
    // is
    // the one `c`'s resolution sets, so `r` got `refused` of its own before `c` failed.
    assertEquals(List.of("c", "r"), called);
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("r")));
  }

  // `c` stands a stone cell on the ground below (0, 9, 0), which is the snapshot's stone at y 1, so
  // its read passes the cell at y 5. A stone `cells` element is at that cell, and another `cells`
  // element at the cell at `path`, line `line`, sets it to air.
  private Map<String, Lowered> groundReadAcrossStoneWithAirAt(String path, int line) {
    var stone =
        new Site.Element(
            "ash",
            new Place.Position("site.ae", 2, 7),
            new Box(new Position(0, 5, 0), new Position(0, 5, 0)),
            "minecraft:stone",
            false);
    var air =
        new Site.Element(
            "gap",
            new Place.Position(path, line, 7),
            new Box(new Position(0, 5, 0), new Position(0, 5, 0)),
            "minecraft:air",
            false);
    var forms =
        Map.of(
            "c",
            List.<Form>of(
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), STONE_PART))));

    return lower(List.of(stone, air), List.of(element("c", "slab")), slab(forms));
  }

  @Test
  void aGroundReadAcrossAWallWithALaterAirOpeningInOneFileIsNotUnseen() {
    // The air is written after the stone in their one file, so it takes the cell, which is the
    // air the read passed.
    Map<String, Lowered> lowered = groundReadAcrossStoneWithAirAt("site.ae", 9);

    assertInstanceOf(Lowered.Composed.class, lowered.get("c"));
  }

  @Test
  void aGroundReadAcrossAnEarlierAirOpeningInOneFileIsUnseenBecauseTheStoneTakesTheCell() {
    Map<String, Lowered> lowered = groundReadAcrossStoneWithAirAt("site.ae", 1);

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadAcrossStoneAndAirOfTwoFilesIsUnseenBecauseTheyConflict() {
    Map<String, Lowered> lowered = groundReadAcrossStoneWithAirAt("other.ae", 9);

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  // An extension element of the kind at `path`, line `line`.
  private static Site.Extension placed(String name, String path, int line) {
    return new Site.Extension(
        name, new Place.Position(path, line, 7), COMPONENT, "slab", Map.of(), Map.of());
  }

  // A `cells` element of one block at (0, 5, 0), written at `path`, line `line`.
  private static Site.Element cellAt(String name, String block, String path, int line) {
    return new Site.Element(
        name,
        new Place.Position(path, line, 7),
        new Box(new Position(0, 5, 0), new Position(0, 5, 0)),
        block,
        false);
  }

  // `c` reads down (0, 9, 0) past dirt, as ground, and stands a stone cell on it. Each element of
  // `setters` sets the one cell at (0, 5, 0) to its block, which the snapshot holds as air. The
  // `cells` elements are beside them.
  private Map<String, Lowered> groundReadPastDirtAcross(
      List<Site.Element> cells, Map<String, BlockState> setters, List<Site.Extension> placed) {
    var forms = new TreeMap<String, List<Form>>();
    forms.put(
        "c",
        List.of(
            new Form.Stamp(
                new Anchor.GroundBelow(
                    new Anchor.At(new Position(0, 9, 0)), List.of("minecraft:dirt")),
                0,
                Map.of(new Position(0, 1, 0), STONE_PART))));
    setters.forEach(
        (name, block) -> forms.put(name, List.of(solid(0, 5, 0, Part.of(BODY, "a", block)))));
    var extensions = new ArrayList<Site.Extension>(placed);
    extensions.add(element("c", "slab"));
    extensions.sort(Comparator.comparing(e -> e.name()));

    return lower(cells, extensions, slab(forms));
  }

  @Test
  void aGroundReadIsNotUnseenForACellsElementThatALaterExtensionElementOfOneFileTakes() {
    // The dirt of `piece` is written after the stone of `cap`, so it takes the cell: the read
    // passes dirt.
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(cellAt("cap", "minecraft:stone", "site.ae", 2)),
            Map.of("piece", DIRT),
            List.of(placed("piece", "site.ae", 5)));

    assertInstanceOf(Lowered.Composed.class, lowered.get("c"));
  }

  @Test
  void aGroundReadIsUnseenForACellsElementThatTakesTheCellFromAnEarlierExtensionElement() {
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(cellAt("cap", "minecraft:stone", "site.ae", 5)),
            Map.of("piece", DIRT),
            List.of(placed("piece", "site.ae", 2)));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadIsUnseenForACellsElementAndAnExtensionElementOfTwoFilesThatConflict() {
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(cellAt("cap", "minecraft:stone", "other.ae", 2)),
            Map.of("piece", DIRT),
            List.of(placed("piece", "site.ae", 5)));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadIsUnseenWhenALaterExtensionElementTakesTheStoneItStoodOn() {
    // The read depends on `alpha`, whose stone it stood on, but `beta` is written later and takes
    // the cell with dirt, so the read would not have stopped there.
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(),
            Map.of("alpha", STONE, "beta", DIRT),
            List.of(placed("alpha", "site.ae", 2), placed("beta", "site.ae", 5)));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadIsUnseenWhenALaterElementTakesTheCellFromTheOneItStoodOnAndACellsElementIsHere() {
    // The read stood on the stone of `beta`, which `alpha`, written last, replaces with dirt.
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(cellAt("cap", "minecraft:dirt", "site.ae", 2)),
            Map.of("alpha", DIRT, "beta", STONE),
            List.of(placed("beta", "site.ae", 3), placed("alpha", "site.ae", 5)));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadIsUnseenWhenALaterElementTakesTheCellFromTheOneItStoodOnWithNoCellsElement() {
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(),
            Map.of("alpha", DIRT, "beta", STONE),
            List.of(placed("beta", "site.ae", 3), placed("alpha", "site.ae", 5)));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
  }

  @Test
  void aGroundReadIsNotUnseenWhenTheExtensionElementItStoodOnTakesTheCell() {
    Map<String, Lowered> lowered =
        groundReadPastDirtAcross(
            List.of(),
            Map.of("alpha", DIRT, "beta", STONE),
            List.of(placed("alpha", "site.ae", 2), placed("beta", "site.ae", 5)));

    assertInstanceOf(Lowered.Composed.class, lowered.get("c"));
  }

  @Test
  void aRefusedReaderOfAPublisherThatGetsAnAnchorFindingGetsDependency() {
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(LEVEL),
            List.of(),
            _ ->
                List.of(
                    new Form.Stamp(
                        new Anchor.Named(new Name("nobody"), new Name("x")),
                        0,
                        Map.of(new Position(0, 0, 0), STONE_PART)),
                    level(1)));
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(LEVEL_OF_ON),
            element -> {
              element.feature(ON_NAME, LEVEL_NAME);

              throw new LoweringRefusal();
            });

    Map<String, Lowered> lowered =
        lower(List.of(element("a", "statue", "m"), element("m", "plinth")), plinth, statue);

    // `a` refused after `m` gave its feature.
    assertEquals(List.of("m", "a"), called);
    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
  }

  @Test
  void aReaderWithInvalidOutputOfAPublisherThatGetsAnAnchorFindingGetsDependency() {
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(LEVEL),
            List.of(),
            _ ->
                List.of(
                    new Form.Mark(
                        new Name("top"), new Anchor.Named(new Name("nobody"), new Name("top"))),
                    level(1)));
    Form top = new Form.Mark(new Name("top"), new Anchor.At(new Position(0, 0, 0)));
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(LEVEL_OF_ON),
            element -> {
              element.feature(ON_NAME, LEVEL_NAME);

              return List.of(top, top);
            });

    Map<String, Lowered> lowered =
        lower(List.of(element("a", "statue", "m"), element("m", "plinth")), plinth, statue);

    // `a` has two marks of one name after `m` gave its feature, but `m` has a finding.
    assertEquals(List.of("m", "a"), called);
    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
  }

  @Test
  void aReaderWithAFindingOfItsOwnGetsDependencyWhenItsPublisherGetsUnseenGround() {
    var scout =
        kind(
            "scout",
            List.of(),
            List.of(LEVEL),
            List.of(),
            _ -> unseenGroundForms(level(1)).get("c"));
    var statue =
        kind(
            "statue",
            List.of(ON),
            List.of(),
            List.of(LEVEL_OF_ON),
            _ ->
                List.of(
                    new Form.Stamp(
                        new Anchor.Named(new Name("nobody"), new Name("x")),
                        0,
                        Map.of(new Position(0, 0, 0), STONE_PART))));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("a", "slab"),
                element("b", "slab"),
                element("c", "scout"),
                element("r", "statue", "c")),
            slab(unseenGroundForms()),
            scout,
            statue);

    // `r` has an anchor finding of its own, and `c` has a finding.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("r")));
  }

  @Test
  void aReaderOfAFacetWhoseContentsTheResolutionChangesGetsUnsettledFacet() {
    // `c` stands a grass cell on the ground below (0, 9, 0), on the stone at y 1 for its candidate,
    // so the grass is at y 2 over the stone of its solid at y 1 to 2. `a` removes that stone, so
    // the resolution stands on the stone at y 0, and the grass is at y 1 with the stone at y 2.
    // The cells are the same two, and their contents are not.
    var forms =
        Map.of(
            "a",
            List.<Form>of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
            "c",
            List.<Form>of(
                new Form.Solid(box(0, 1, 0, 0, 2, 0), STONE_PART),
                new Form.Stamp(
                    new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                    0,
                    Map.of(new Position(0, 1, 0), Part.of(BODY, "b", GRASS)))));
    var given = new ArrayList<Object>();
    var watcher =
        kind(
            "watcher",
            List.of(ON),
            List.of(),
            List.of(BODY_OF_ON),
            element -> {
              Facet body = element.facet(ON_NAME, BODY.name());

              given.add(body.content(new Position(0, 1, 0)).block());
              given.add(body.content(new Position(0, 2, 0)).block());

              return List.of(solid(9, 9, 9, STONE_PART));
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "slab"), element("c", "slab"), element("r", "watcher", "c")),
            slab(forms),
            watcher);

    // The facet `r` was given holds the cells `c`'s resolution sets, with the contents
    // swapped.
    assertEquals(List.of("minecraft:stone", "minecraft:grass_block"), given);
    assertEquals(
        Map.of(
            new Position(0, 1, 0),
            "minecraft:grass_block",
            new Position(0, 2, 0),
            "minecraft:stone"),
        blocks(lowered.get("c")));
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("r")));
  }

  @Test
  void theFormsOfALowererPublishEachDeclaredFeatureOnceWithItsType() {
    var stone = new Form.Feature(LEVEL_NAME, new Value.OfResourceId("minecraft:stone"));
    var depth = new Form.Feature(new Name("depth"), new Value.OfInteger(1));
    Form top = new Form.Mark(new Name("top"), new Anchor.At(new Position(0, 0, 0)));
    Part frame =
        Part.of(
            new Role(new RoleName("shapes:frame"), SpatialClass.BODY, Scope.UNSCOPED), "a", STONE);
    List<Map.Entry<Cause, List<Form>>> wrong =
        List.of(
            Map.entry(Cause.MISSING_FEATURE, List.of()),
            // The declared feature that no form gives is the cause only when no form breaks
            // another rule.
            Map.entry(Cause.DUPLICATE_MARK, List.of(top, top)),
            Map.entry(Cause.FOREIGN_ROLE, List.of(solid(0, 0, 0, frame))),
            Map.entry(Cause.DUPLICATE_FEATURE, List.of(level(1), level(1))),
            Map.entry(Cause.FEATURE_TYPE, List.of(stone)),
            Map.entry(Cause.UNDECLARED_FEATURE, List.of(level(1), depth)),
            // The earliest form that breaks a rule gives the cause, and a form that breaks two
            // gives the one the contract lists first.
            Map.entry(Cause.UNDECLARED_FEATURE, List.of(depth, level(1), level(1))),
            Map.entry(Cause.FEATURE_TYPE, List.of(stone, level(1))),
            Map.entry(Cause.DUPLICATE_FEATURE, List.of(level(1), stone)));

    for (Map.Entry<Cause, List<Form>> breach : wrong) {
      var plinth = kind("plinth", List.of(), List.of(LEVEL), List.of(), _ -> breach.getValue());

      Map<String, Lowered> lowered = lower(List.of(element("m", "plinth")), plinth);

      assertEquals(Set.of(breach.getKey()), causes(lowered.get("m")), breach.getValue().toString());
    }

    var slab = slab(Map.of("s", List.of(level(1))));

    Map<String, Lowered> lowered = lower(List.of(element("s", "slab")), slab);

    assertEquals(Set.of(Cause.UNDECLARED_FEATURE), causes(lowered.get("s")));
  }

  // The class of what the call throws, or `Void` when it returns.
  private static Class<?> thrown(Runnable call) {
    try {
      call.run();
      return Void.class;
    } catch (RuntimeException e) {
      return e.getClass();
    }
  }
}
