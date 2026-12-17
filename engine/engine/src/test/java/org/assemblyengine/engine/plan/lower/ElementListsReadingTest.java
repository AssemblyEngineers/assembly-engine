package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import org.assemblyengine.extension.api.Element;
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
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what lowering does with a list of element names for a name that is not the first, and with
/// publishers that differ: an element is unsettled by a facet read through the second name, the
/// first refusal of a read stands whichever index each read had, the values of a read are given in
/// the order of the names, and a composed read through a list is chained and rechecked for every
/// name.
class ElementListsReadingTest {
  private static final String COMPONENT = "fixture.lists";
  private static final Role BODY =
      new Role(new RoleName("lists:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role SHELL =
      new Role(new RoleName("lists:shell"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final BlockState STONE_BLOCK = new BlockState("minecraft:stone", Map.of());
  private static final Part STONE_PART = Part.of(BODY, "a", STONE_BLOCK);
  private static final Name ARMS = new Name("arms");
  private static final Name SPUR = new Name("spur");
  private static final Name ON = new Name("on");
  private static final Name SIZE = new Name("size");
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
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14))),
              PlanData.unsafe(1, 0)));

  private static Box box(long x, long y) {
    return new Box(new Position(x, y, 0), new Position(x, y, 0));
  }

  private static Form solid(long x, long y, Part part) {
    return new Form.Solid(box(x, y), part);
  }

  private static Registration kind(
      String name, List<Member> members, List<Member> features, List<Read> reads, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(SHELL.name().text(), SHELL);
    return new Registration(
        name, COMPONENT, members, features, reads, new Lowers.Forms(lowerer), roles);
  }

  /// A kind that publishes the feature `size` and gives the forms and the size its element has in
  /// the maps, and a size of 1 when it has none.
  private static Registration road(Map<String, List<Form>> forms, Map<String, Long> sizes) {
    return kind(
        "road",
        List.of(),
        List.of(new Member(SIZE, Member.Type.INTEGER)),
        List.of(),
        element -> {
          var given = new ArrayList<>(forms.getOrDefault(element.name().text(), List.of()));
          given.add(
              new Form.Feature(
                  SIZE, new Value.OfInteger(sizes.getOrDefault(element.name().text(), 1L))));
          return given;
        });
  }

  /// A kind that names a list of roads and an optional spur, and reads the facet and the size of
  /// each road of the list and the facet of the spur.
  private static Registration hub(Lowerer lowerer) {
    return kind(
        "hub",
        List.of(Member.elements(ARMS), Member.optional(SPUR, Member.Type.ELEMENT)),
        List.of(),
        List.of(
            new Read.OfFacet(ARMS, BODY.name()),
            new Read.OfFeature(ARMS, SIZE),
            new Read.OfFacet(SPUR, BODY.name())),
        lowerer);
  }

  /// A kind in phase 2 that reads the composed facet of each road its list names.
  private static Registration deck(Lowerer lowerer) {
    return kind(
        "deck",
        List.of(Member.elements(ARMS)),
        List.of(),
        List.of(new Read.OfComposedFacet(ARMS, SHELL.name())),
        lowerer);
  }

  /// A deck that reads the composed facet through each of its names.
  private static Lowerer readsEach() {
    return element -> {
      for (int index = 0; index < element.count(ARMS); index++) {
        element.composedFacet(ARMS, index, SHELL.name());
      }
      return List.of();
    };
  }

  /// A kind in phase 2 that reads the composed facet of the one element it names, and sets a body
  /// above each cell of it.
  private static Registration echo() {
    return kind(
        "echo",
        List.of(new Member(ON, Member.Type.ELEMENT)),
        List.of(),
        List.of(new Read.OfComposedFacet(ON, SHELL.name())),
        element -> {
          var forms = new ArrayList<Form>();
          var facet = element.composedFacet(ON, SHELL.name());
          for (long y = 0; y <= 1; y++) {
            for (long x = 0; x < 32; x++) {
              if (facet.sets(new Position(x, y, 0))) {
                forms.add(solid(x, y + 1, STONE_PART));
              }
            }
          }
          return forms;
        });
  }

  private static Site.Extension listed(String name, String kind, String... arms) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        kind,
        Map.of("arms", new Site.MemberValue.ElementsValue(List.of(arms))),
        Map.of());
  }

  private static Site.Extension plain(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  private static Site.Extension on(String name, String on) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        "echo",
        Map.of("on", new Site.MemberValue.ElementValue(on)),
        Map.of());
  }

  private static Map<String, Lowered> lower(List<Site.Extension> elements, Registration... kinds) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(kinds), SNAPSHOT, PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }
    return lowered;
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  /// The forms of the roads of the facet tests: `a_road` stays where it is, and `b_road` stands on
  /// the ground below (0, 9, 0), which is the stone at y 1 for its candidate and the stone `g` sets
  /// at y 2 and 3 for its resolution, so the cells it sets differ from the facet that was given.
  private static Map<String, List<Form>> unsettledRoads() {
    return Map.of(
        "a_road",
        List.of(solid(5, 5, STONE_PART)),
        "b_road",
        List.of(
            new Form.Stamp(
                new Anchor.GroundBelow(new Anchor.At(new Position(0, 9, 0)), List.of()),
                0,
                Map.of(new Position(0, 1, 0), STONE_PART))),
        "g",
        List.of(solid(0, 2, STONE_PART), solid(0, 3, STONE_PART)));
  }

  private static List<Site.Extension> facetSite(String... arms) {
    return List.of(
        plain("a_road", "road"),
        plain("b_road", "road"),
        plain("g", "road"),
        listed("hub", "hub", arms));
  }

  /// Reads through the absent spur, as a lowerer that catches the failure does.
  private static void readsTheAbsentSpur(Element element) {
    try {
      element.facet(SPUR, BODY.name());
    } catch (IllegalStateException absent) {
      assertTrue(absent.getMessage().contains("spur"), absent.getMessage());
    }
  }

  @Test
  void aFacetReadThroughTheSecondNameThatComesOutUnsettledUnsettlesTheElement() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("a_road", "b_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 1, BODY.name());
              return List.of();
            }));

    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("hub")));
    assertInstanceOf(Lowered.Composed.class, lowered.get("a_road"));
    assertInstanceOf(Lowered.Composed.class, lowered.get("b_road"));
  }

  @Test
  void aListWhoseNamesAllSettleLeavesTheElementLowered() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("a_road", "a_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 0, BODY.name());
              element.facet(ARMS, 1, BODY.name());
              return List.of();
            }));

    assertInstanceOf(Lowered.Composed.class, lowered.get("hub"));
  }

  @Test
  void anUnsettledFacetReadBeforeTheRefusalKeepsUnsettledFacetWhateverItsIndex() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("a_road", "b_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 1, BODY.name());
              readsTheAbsentSpur(element);
              return List.of();
            }));

    // The first refusal is the facet of index 1, and the facet of index 0 was not read at all.
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("hub")));
  }

  @Test
  void anUnsettledFacetReadAfterTheRefusalChangesNothingWhateverTheOrderOfTheNames() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("b_road", "a_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 1, BODY.name());
              readsTheAbsentSpur(element);
              element.facet(ARMS, 0, BODY.name());
              return List.of();
            }));

    // Index 1 is the settled road, and the unsettled road at index 0 is read after the refusal.
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("hub")));
  }

  @Test
  void aRefusalBeforeAnyFacetReadIsDependencyEvenWhenTheSecondNameIsUnsettled() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("a_road", "b_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              readsTheAbsentSpur(element);
              element.facet(ARMS, 1, BODY.name());
              return List.of();
            }));

    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("hub")));
  }

  @Test
  void theFeatureOfEachNameIsGivenAtTheIndexOfItsName() {
    var seen = new ArrayList<Long>();
    var forms = Map.of("north_road", List.of(solid(1, 0, STONE_PART)));

    lower(
        List.of(
            plain("north_road", "road"),
            plain("south_road", "road"),
            listed("hub", "hub", "north_road", "south_road")),
        road(forms, Map.of("north_road", 3L, "south_road", 7L)),
        hub(element -> {
          seen.add(((Value.OfInteger) element.feature(ARMS, 0, SIZE)).integer());
          seen.add(((Value.OfInteger) element.feature(ARMS, 1, SIZE)).integer());
          return List.of();
        }));

    assertEquals(List.of(3L, 7L), seen);
  }

  @Test
  void theFacetAndTheComposedFacetOfEachNameAreGivenAtTheIndexOfItsName() {
    var facets = new ArrayList<List<Boolean>>();
    var composed = new ArrayList<List<Boolean>>();
    var forms =
        Map.of(
            "north_road", List.of(solid(1, 0, Part.of(SHELL, "n", STONE_BLOCK))),
            "south_road", List.of(solid(9, 0, Part.of(SHELL, "s", STONE_BLOCK))));
    var bodies =
        Map.of(
            "north_road", List.of(solid(1, 0, Part.of(BODY, "n", STONE_BLOCK))),
            "south_road", List.of(solid(9, 0, Part.of(BODY, "s", STONE_BLOCK))));
    var north = new Position(1, 0, 0);
    var south = new Position(9, 0, 0);

    lower(
        List.of(
            plain("north_road", "road"),
            plain("south_road", "road"),
            listed("deck", "deck", "north_road", "south_road")),
        road(forms, Map.of()),
        deck(element -> {
          for (int index = 0; index < 2; index++) {
            var given = element.composedFacet(ARMS, index, SHELL.name());
            composed.add(List.of(given.sets(north), given.sets(south)));
          }
          return List.of();
        }));
    lower(
        List.of(
            plain("north_road", "road"),
            plain("south_road", "road"),
            listed("hub", "hub", "north_road", "south_road")),
        road(bodies, Map.of()),
        hub(element -> {
          for (int index = 0; index < 2; index++) {
            var given = element.facet(ARMS, index, BODY.name());
            facets.add(List.of(given.sets(north), given.sets(south)));
          }
          return List.of();
        }));

    assertEquals(List.of(List.of(true, false), List.of(false, true)), composed);
    assertEquals(List.of(List.of(true, false), List.of(false, true)), facets);
  }

  @Test
  void aCompositeReadThroughANameThatReadsOneItselfIsChainedWhereverTheNameStands() {
    var forms = Map.of("a_road", List.of(solid(1, 0, Part.of(SHELL, "s", STONE_BLOCK))));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                plain("a_road", "road"),
                listed("c", "deck", "a_road"),
                listed("first", "deck", "a_road", "c"),
                listed("second", "deck", "c", "a_road")),
            road(forms, Map.of()),
            deck(readsEach()));

    assertInstanceOf(Lowered.Composed.class, lowered.get("c"));
    assertEquals(Set.of(Cause.COMPOSED_CHAIN), causes(lowered.get("first")));
    assertEquals(Set.of(Cause.COMPOSED_CHAIN), causes(lowered.get("second")));
  }

  @Test
  void aComposedFacetThatChangesForTheSecondNameUnsettlesTheElement() {
    var forms =
        Map.of(
            "q", List.of(solid(20, 1, Part.of(SHELL, "q", STONE_BLOCK))),
            "mm", List.of(solid(5, 1, Part.of(SHELL, "m", STONE_BLOCK))),
            "pp", List.of(solid(5, 0, Part.of(SHELL, "p", STONE_BLOCK))));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                plain("q", "road"),
                plain("mm", "road"),
                plain("pp", "road"),
                on("ow", "pp"),
                listed("hub", "deck", "q", "mm")),
            road(forms, Map.of()),
            echo(),
            deck(readsEach()));

    // `ow` sets a body at (5, 1) above the cell `pp` sets, which takes it from the envelope `mm`
    // sets after `hub` read what the composition awarded `mm`. `q` is the first name and is not
    // touched.
    assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowered.get("hub")));
  }

  @Test
  void aComposedFacetThatChangesForNoNameLeavesTheElementLowered() {
    var forms =
        Map.of(
            "q", List.of(solid(20, 1, Part.of(SHELL, "q", STONE_BLOCK))),
            "mm", List.of(solid(5, 1, Part.of(SHELL, "m", STONE_BLOCK))),
            "pp", List.of(solid(7, 0, Part.of(SHELL, "p", STONE_BLOCK))));

    Map<String, Lowered> lowered =
        lower(
            List.of(
                plain("q", "road"),
                plain("mm", "road"),
                plain("pp", "road"),
                on("ow", "pp"),
                listed("hub", "deck", "q", "mm")),
            road(forms, Map.of()),
            echo(),
            deck(readsEach()));

    assertInstanceOf(Lowered.Composed.class, lowered.get("hub"));
  }

  @Test
  void aFacetReadThroughTheFirstOfTwoNamesThatComesOutUnsettledUnsettlesTheElement() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("b_road", "a_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 0, BODY.name());
              return List.of();
            }));

    // Only index 0 is read, and the road at index 1 settles, so a check of the last name alone
    // would find nothing.
    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("hub")));
  }

  @Test
  void aFacetReadThroughTheThirdOfThreeNamesThatComesOutUnsettledUnsettlesTheElement() {
    Map<String, Lowered> lowered =
        lower(
            facetSite("a_road", "a_road", "b_road"),
            road(unsettledRoads(), Map.of()),
            hub(element -> {
              element.facet(ARMS, 2, BODY.name());
              return List.of();
            }));

    assertEquals(Set.of(Cause.UNSETTLED_FACET), causes(lowered.get("hub")));
  }

  /// The elements of the composed tests: `ow` sets a body at (5, 1), above the cell `pp` sets,
  /// which takes that cell from the envelope `mm` sets, after the list read what the composition
  /// awarded `mm`. `q` is never touched.
  private static Map<String, Lowered> lowerDeckOver(String... arms) {
    var forms =
        Map.of(
            "q", List.of(solid(20, 1, Part.of(SHELL, "q", STONE_BLOCK))),
            "mm", List.of(solid(5, 1, Part.of(SHELL, "m", STONE_BLOCK))),
            "pp", List.of(solid(5, 0, Part.of(SHELL, "p", STONE_BLOCK))));

    return lower(
        List.of(
            plain("q", "road"),
            plain("mm", "road"),
            plain("pp", "road"),
            on("ow", "pp"),
            listed("hub", "deck", arms)),
        road(forms, Map.of()),
        echo(),
        deck(readsEach()));
  }

  @Test
  void aComposedFacetThatChangesForTheFirstNameUnsettlesTheElement() {
    assertEquals(Set.of(Cause.COMPOSED_UNSETTLED), causes(lowerDeckOver("mm", "q").get("hub")));
  }

  @Test
  void aComposedFacetThatChangesForTheThirdOfThreeNamesUnsettlesTheElement() {
    assertEquals(
        Set.of(Cause.COMPOSED_UNSETTLED), causes(lowerDeckOver("q", "q", "mm").get("hub")));
  }
}
