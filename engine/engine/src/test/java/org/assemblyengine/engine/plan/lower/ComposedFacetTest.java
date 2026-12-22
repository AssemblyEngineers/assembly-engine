package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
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

/// Pins the composed facet reads: the two phases, what the composition of the first phase awards a
/// publisher, and the findings a composed read adds.
class ComposedFacetTest {
  private static final String COMPONENT = "fixture.composed";
  private static final Role BODY =
      new Role(new RoleName("composed:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role SHELL =
      new Role(new RoleName("composed:shell"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final Role OVERLAY =
      new Role(new RoleName("composed:overlay"), SpatialClass.OVERLAY, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final String FENCE = "minecraft:oak_fence";

  private static final Name ON_NAME = new Name("on");
  private static final Name BY_NAME = new Name("by");
  private static final Name LEVEL_NAME = new Name("level");
  private static final Member ON = new Member(ON_NAME, Member.Type.ELEMENT);
  private static final Member BY = new Member(BY_NAME, Member.Type.ELEMENT);
  private static final Member LEVEL = new Member(LEVEL_NAME, Member.Type.INTEGER);
  private static final Read SHELL_OF_ON = new Read.OfComposedFacet(ON_NAME, SHELL.name());
  private static final Read OVERLAY_OF_ON = new Read.OfComposedFacet(ON_NAME, OVERLAY.name());
  private static final Read LEVEL_OF_ON = new Read.OfFeature(ON_NAME, LEVEL_NAME);

  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));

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
                  List.of(PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 256 * 16))),
              PlanData.unsafe(1, 0)));

  /// The names of the elements whose lowerer the engine called, in the order it called them.
  private final List<String> called = new ArrayList<>();

  /// The composed facet each echo's lowerer was given, by the element's name.
  private final Map<String, Facet> given = new TreeMap<>();

  // A kind of the component whose lowerer notes each call.
  private Registration kind(
      String name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    for (Role role : List.of(BODY, SHELL, OVERLAY)) {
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

  // A kind that reads the composed facet of the role `read` through `on`, and gives a stone cell
  // above each cell the facet holds in the layers 0 and 1, tagged `echo`, and the feature `level`.
  private Registration echo(Read read, Role role) {
    return echo(read, role, List.of());
  }

  // The kind of `echo`, whose elements also give the forms `more`.
  private Registration echo(Read read, Role role, List<Form> more) {
    return kind(
        "echo",
        List.of(ON),
        List.of(LEVEL),
        List.of(read),
        element -> {
          Facet facet = element.composedFacet(ON_NAME, role.name());
          given.put(element.name().text(), facet);

          var forms = new ArrayList<Form>();
          for (long y = 0; y <= 1; y++) {
            for (long x = 0; x < 8; x++) {
              var at = new Position(x, y, 0);
              if (facet.sets(at)) {
                forms.add(solid(x, y + 1, Part.of(BODY, "echo", facet.content(at))));
              }
            }
          }

          forms.add(new Form.Feature(LEVEL_NAME, new Value.OfInteger(0)));
          forms.addAll(more);

          return forms;
        });
  }

  // A kind that reads the feature `level` of the element `on` names and the composed facet of the
  // element `by` names, so it is in phase 2 and waits for the first.
  private Registration tail() {
    return kind(
        "tail",
        List.of(ON, BY),
        List.of(),
        List.of(LEVEL_OF_ON, new Read.OfComposedFacet(BY_NAME, SHELL.name())),
        _ -> List.of());
  }

  private static Site.Extension element(String name, String kind, String on) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        kind,
        Map.of("on", new Site.MemberValue.ElementValue(on)),
        Map.of());
  }

  private static Site.Extension element(String name, String kind, String on, String by) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        kind,
        Map.of(
            "on", new Site.MemberValue.ElementValue(on),
            "by", new Site.MemberValue.ElementValue(by)),
        Map.of());
  }

  private static Site.Extension element(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  private static Map<String, Lowered> lower(
      List<Site.Extension> elements, Map<String, List<String>> merges, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        Lowering.lower(
            List.of(kinds),
            new Lowering.Inputs(site, SNAPSHOT, PlanData.registry(), Map.of(), Map.of(), merges))) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  private static Map<String, Lowered> lower(List<Site.Extension> elements, Registration... kinds) {
    return lower(elements, Map.of(), kinds);
  }

  private static Box box(long x, long y) {
    return new Box(new Position(x, y, 0), new Position(x, y, 0));
  }

  private static Form solid(long x, long y, Part part) {
    return new Form.Solid(box(x, y), part);
  }

  private static Form row(long from, long to, long y, Part part) {
    return new Form.Solid(new Box(new Position(from, y, 0), new Position(to, y, 0)), part);
  }

  // The cells an element sets, by the block of each.
  private static Map<Position, String> blocks(Lowered lowered) {
    var blocks = new TreeMap<Position, String>(Coordinates.BOTTOM_UP);
    assertInstanceOf(Lowered.Composed.class, lowered)
        .cells()
        .forEach((at, cell) -> blocks.put(at, cell.block()));

    return blocks;
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  private static Position at(long x, long y) {
    return new Position(x, y, 0);
  }

  @Test
  void aComposedFacetIsTheCellsThePublisherKeepsOnceThePhaseOneElementsCompose() {
    var slab =
        slab(
            Map.of(
                "m",
                List.of(row(0, 2, 0, Part.of(SHELL, "s", STONE))),
                "z",
                List.of(solid(1, 0, Part.of(BODY, "w", DIRT)))));

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "echo", "m"), element("m", "slab"), element("z", "slab")),
            echo(SHELL_OF_ON, SHELL),
            slab);

    // `a` is first by name and ready once `m` is, and is still lowered after `z`.
    assertEquals(List.of("m", "z", "a"), called);
    // `z` takes the cell at x 1 from `m`, so the facet holds the other two.
    assertEquals(
        Map.of(at(0, 1), "minecraft:stone", at(2, 1), "minecraft:stone"), blocks(lowered.get("a")));
    // The facet holds the composed content of its cells.
    assertTrue(given.get("a").sets(new Position(2, 0, 0)));
    assertEquals(STONE, given.get("a").content(new Position(2, 0, 0)));
    assertEquals(new Box(new Position(0, 0, 0), new Position(2, 0, 0)), given.get("a").bounds());
  }

  @Test
  void aFacetThatTheCompositionAwardsNoCellIsEmptyAndNotNull() {
    var slab =
        slab(
            Map.of(
                "m",
                List.of(solid(1, 0, Part.of(SHELL, "s", STONE))),
                "z",
                List.of(solid(1, 0, Part.of(BODY, "w", DIRT)))));

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "echo", "m"), element("m", "slab"), element("z", "slab")),
            echo(SHELL_OF_ON, SHELL),
            slab);

    assertNotNull(given.get("a"));
    assertTrue(given.get("a").isEmpty());
    assertThrows(IllegalStateException.class, () -> given.get("a").bounds());
    assertEquals(Map.of(), blocks(lowered.get("a")));
  }

  @Test
  void aCellTheRoleIsNotOwnedUnderIsNotInTheFacet() {
    var slab =
        slab(
            Map.of(
                "m",
                List.of(
                    solid(0, 0, Part.of(SHELL, "s", STONE)),
                    solid(1, 0, Part.of(BODY, "b", DIRT)))));

    lower(List.of(element("a", "echo", "m"), element("m", "slab")), echo(SHELL_OF_ON, SHELL), slab);

    // The cell at x 1 is `m`'s, under another role.
    assertTrue(given.get("a").sets(new Position(0, 0, 0)));
    assertEquals(false, given.get("a").sets(new Position(1, 0, 0)));
  }

  @Test
  void anElementThatReadsTheComposedFacetOfAnElementInPhaseTwoIsNeverLoweredAndGetsComposedChain() {
    var slab = slab(Map.of("m", List.of(solid(0, 0, Part.of(SHELL, "s", STONE)))));

    Map<String, Lowered> lowered =
        lower(
            List.of(element("b", "echo", "m"), element("c", "echo", "b"), element("m", "slab")),
            echo(SHELL_OF_ON, SHELL),
            slab);

    assertEquals(List.of("m", "b"), called);
    assertEquals(Set.of(Cause.COMPOSED_CHAIN), causes(lowered.get("c")));
    assertEquals(Map.of(at(0, 1), "minecraft:stone"), blocks(lowered.get("b")));
  }

  @Test
  void aReaderOfAFailedPublisherGetsDependencyAndIsNotLowered() {
    var refusing =
        kind(
            "refusing",
            List.of(),
            List.of(),
            List.of(),
            _ -> {
              throw new org.assemblyengine.extension.api.lowering.LoweringRefusal();
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(element("a", "echo", "m"), element("m", "refusing")),
            echo(SHELL_OF_ON, SHELL),
            refusing);

    assertEquals(List.of("m"), called);
    assertEquals(Set.of(Cause.REFUSED), causes(lowered.get("m")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("a")));
  }

  @Test
  void aFacetThatChangesOnceTheElementsOfPhaseTwoAreLoweredIsUnsettledAndItsDependentsFail() {
    var slab =
        slab(
            Map.of(
                "mm", List.of(solid(5, 1, Part.of(SHELL, "s", STONE))),
                "pp", List.of(solid(5, 0, Part.of(SHELL, "s", STONE)))));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("ec", "echo", "mm"),
                element("mm", "slab"),
                element("ow", "echo", "pp"),
                element("pp", "slab"),
                element("tl", "tail", "ec", "pp"),
                element("tl2", "tail", "ec", "mm")),
            echo(SHELL_OF_ON, SHELL),
            slab,
            tail());

    // `ow` sets the cell at (5, 1) with a body, which takes it from `mm`'s envelope
    // after `ec` read it awarded to `mm`.
    assertEquals(List.of("mm", "pp", "ec", "ow", "tl", "tl2"), called);
    assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowered.get("ec")));
    assertEquals(Map.of(at(5, 1), "minecraft:stone"), blocks(lowered.get("ow")));
    // `tl` read the feature of `ec`, which has a finding now.
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("tl")));
    // `tl2` reads the feature of `ec` too, and its own facet of `mm` differs in the same pass as
    // `ec`'s does, so it differs and depends on a failed element: `dependency`.
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("tl2")));
    // `mm` loses its cell and is not the one with a finding.
    assertEquals(Map.of(at(5, 1), "minecraft:stone"), blocks(lowered.get("mm")));
  }

  @Test
  void aSpanOverNoCellChangesNothingOfAFacetThatTheReadersOwnCellsUnsettle() {
    var missed = List.<Form>of(new Form.Span(box(20, 9), "x"));
    var shell = Part.of(SHELL, "s", STONE);
    var one = slab(Map.of("mm", List.of(solid(5, 0, shell))));
    var two = slab(Map.of("mm", List.of(solid(5, 0, shell), solid(5, 1, shell))));
    var elements = List.of(element("ec", "echo", "mm"), element("mm", "slab"));

    // `ec` sets a body above each cell of the facet, which in `two` takes a cell of `mm`.
    assertEquals(
        Set.of("x"),
        assertInstanceOf(
                Lowered.Composed.class,
                lower(elements, echo(SHELL_OF_ON, SHELL, missed), one).get("ec"))
            .carrying()
            .empty());
    assertEquals(
        Set.of(Cause.COMPOSED_UNSETTLED),
        causes(lower(elements, echo(SHELL_OF_ON, SHELL, missed), two).get("ec")));
  }

  // A kind that sets a body above each cell of the facet its publisher gave, and the forms `more`.
  private Registration copy(List<Form> more) {
    return kind(
        "copy",
        List.of(ON),
        List.of(),
        List.of(new Read.OfFacet(ON_NAME, SHELL.name())),
        element -> {
          Facet facet = element.facet(ON_NAME, SHELL.name());

          var forms = new ArrayList<Form>(more);
          for (long y = 0; y <= 1; y++) {
            var at = new Position(3, y, 0);
            if (facet.sets(at)) {
              forms.add(solid(3, y + 1, Part.of(BODY, "copy", facet.content(at))));
            }
          }

          return forms;
        });
  }

  @Test
  void aSpanOverNoCellOfOneElementUnsettlesNoFacetThatAnotherReads() {
    var dirt = Part.of(SHELL, "s", DIRT);
    var publisher = slab(Map.of("b", List.of(solid(3, 0, dirt), solid(3, 1, dirt))));
    var elements =
        List.of(element("a", "echo", "b"), element("b", "slab"), element("c", "copy", "b"));
    var own = List.<Form>of(solid(3, 1, Part.of(SHELL, "s", STONE)));
    var missed = List.<Form>of(new Form.Span(box(20, 9), "x"));

    Map<String, Lowered> lowered =
        lower(elements, echo(SHELL_OF_ON, SHELL, own), copy(missed), publisher);

    // `c` takes the cell at y 1 from `b`, so `a` reads the cell below and sets a body above it.
    assertEquals(Map.of(at(3, 1), "minecraft:dirt"), blocks(lowered.get("a")));
    assertEquals(
        Map.of(at(3, 1), "minecraft:dirt", at(3, 2), "minecraft:dirt"), blocks(lowered.get("c")));
  }

  @Test
  void aRefusingReaderOfAnElementThatFailsOnceTheFacetsAreRecheckedGetsDependency() {
    var slab =
        slab(
            Map.of(
                "mm", List.of(solid(5, 1, Part.of(SHELL, "s", STONE))),
                "pp", List.of(solid(5, 0, Part.of(SHELL, "s", STONE)))));
    var refusingTail =
        kind(
            "refusingtail",
            List.of(ON, BY),
            List.of(),
            List.of(LEVEL_OF_ON, new Read.OfComposedFacet(BY_NAME, SHELL.name())),
            _ -> {
              throw new LoweringRefusal();
            });

    Map<String, Lowered> lowered =
        lower(
            List.of(
                element("ec", "echo", "mm"),
                element("mm", "slab"),
                element("ow", "echo", "pp"),
                element("pp", "slab"),
                element("rt", "refusingtail", "ec", "pp")),
            echo(SHELL_OF_ON, SHELL),
            slab,
            refusingTail);

    // `ec` is unsettled once `ow` takes its cell, and `rt` refused for its own reasons, but it
    // read `ec`'s facet, so it gets `dependency` rather than keeping `refused`.
    assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowered.get("ec")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("rt")));
  }

  // A column of envelope cells at y 0, 1 and 2 of `ss`, `sp` and `sq`: the echo of `ss` takes the
  // cell of `sp`, the one named `taker` reads `sp` and takes the cell of `sq`, and `bb` reads `sq`.
  private Map<String, Lowered> twoReaders(String taker) {
    var slab =
        slab(
            Map.of(
                "ss", List.of(solid(5, 0, Part.of(SHELL, "s", STONE))),
                "sp", List.of(solid(5, 1, Part.of(SHELL, "s", STONE))),
                "sq", List.of(solid(5, 2, Part.of(SHELL, "s", STONE)))));

    var elements = new ArrayList<Site.Extension>();
    elements.add(element("bb", "echo", "sq"));
    elements.add(element("cc", "echo", "ss"));
    elements.add(element(taker, "echo", "sp"));
    elements.add(element("ss", "slab"));
    elements.add(element("sp", "slab"));
    elements.add(element("sq", "slab"));

    elements.sort(java.util.Comparator.comparing(Site.Extension::name));

    return lower(elements, echo(SHELL_OF_ON, SHELL), slab);
  }

  @Test
  void everyReaderWhoseFacetDiffersInAPassFailsInThatPassWhateverTheNames() {
    for (String taker : List.of("aa", "zz")) {
      Map<String, Lowered> lowered = twoReaders(taker);

      // The facets of `bb` and of the taker both differ from the first composition.
      assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowered.get(taker)), taker);
      assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowered.get("bb")), taker);
      assertEquals(Map.of(at(5, 1), "minecraft:stone"), blocks(lowered.get("cc")));
    }
  }

  @Test
  void aCellThatConflictsIsInNoComposedFacet() {
    var slab =
        slab(
            Map.of(
                "pp", List.of(solid(1, 0, Part.of(OVERLAY, "o", new BlockState(FENCE, Map.of())))),
                "qq", List.of(solid(1, 0, Part.of(OVERLAY, "o", STONE)))));

    Map<String, Lowered> lowered =
        lower(
            List.of(element("ee", "echo", "pp"), element("pp", "slab"), element("qq", "slab")),
            echo(OVERLAY_OF_ON, OVERLAY),
            slab);

    // The cell is owned by neither of its two contenders.
    assertTrue(given.get("ee").isEmpty());
    assertEquals(Map.of(), blocks(lowered.get("ee")));
  }

  @Test
  void aSiteWithNoComposedReadLowersInOnePhase() {
    var slab =
        slab(
            Map.of(
                "m", List.of(solid(0, 0, Part.of(SHELL, "s", STONE))),
                "z", List.of(solid(1, 0, Part.of(SHELL, "s", STONE)))));
    var statue = kind("statue", List.of(ON), List.of(), List.of(LEVEL_OF_ON), _ -> List.of());
    var plinth =
        kind(
            "plinth",
            List.of(),
            List.of(LEVEL),
            List.of(),
            _ -> List.of(new Form.Feature(LEVEL_NAME, new Value.OfInteger(1))));

    lower(
        List.of(element("a", "statue", "p"), element("p", "plinth"), element("z", "slab")),
        statue,
        plinth,
        slab);

    // `a` is lowered before `z`, as the name order puts them without a phase 2.
    assertEquals(List.of("p", "a", "z"), called);
  }

  @Test
  void aMergedCellIsTheFirstOverlaysByNameAndTheOthersCoOwnItWithoutOwningIt() {
    var fence =
        Map.of(
            "aa",
            List.of(
                solid(0, 0, Part.of(OVERLAY, "o", new BlockState(FENCE, Map.of("north", "true"))))),
            "bb",
            List.of(
                solid(0, 0, Part.of(OVERLAY, "o", new BlockState(FENCE, Map.of("east", "true"))))));
    var merges = Map.of(FENCE, List.of("east", "north"));

    lower(
        List.of(
            element("e1", "echo", "aa"),
            element("e2", "echo", "bb"),
            element("aa", "slab"),
            element("bb", "slab")),
        merges,
        echo(OVERLAY_OF_ON, OVERLAY),
        slab(fence));

    // `aa` owns the merged cell and `bb` only co-owns it.
    assertEquals(
        Map.of("east", "true", "north", "true"),
        given.get("e1").content(new Position(0, 0, 0)).properties());
    assertTrue(given.get("e2").isEmpty());
  }
}
