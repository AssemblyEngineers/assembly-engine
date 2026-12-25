package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.solve.FormLowering;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the clauses of spans and carriers that the fixtures' model cannot state: which cells are
/// asked where elements share them or a guarded solid leaves them, which carriers count, the
/// elements a failure silences, which spans hold none of their element's cells and which elements
/// claim a stretch that another claims too.
class CarriedSpansPlanTest {
  private static final String COMPONENT = "fixture.spans";
  private static final Role BODY = role("body", SpatialClass.BODY);
  private static final Role SHELL = role("shell", SpatialClass.ENVELOPE);
  private static final Role SURFACE = role("surface", SpatialClass.SURFACE);
  private static final Role OVERLAY = role("overlay", SpatialClass.OVERLAY);
  private static final Role EARTH = role("earth", SpatialClass.EARTH);
  private static final Part STONE = part(BODY, "stone");
  private static final Part DIRT = part(BODY, "dirt");
  private static final Part DIRT_SHELL = part(SHELL, "dirt");
  private static final Name RADIUS = new Name("min_radius");
  private static final Name ON = new Name("on");
  private static final GroupSettings UNSET_RADIUS =
      new GroupSettings(
          Map.of(
              COMPONENT,
              new SettingsDeclaration(
                  new Name("transport"), List.of(Member.required(RADIUS, Member.Type.INTEGER)))),
          Map.of());

  /// One chunk, 16 layers from y 0.
  private static final Box BOUNDS = box(0, 0, 0, 15, 15, 15);

  /// A snapshot whose chunk is stone in layer 0 and air above, and which holds no other chunk.
  private static final StoredSnapshot SNAPSHOT =
      new StoredSnapshot(
          "minecraft:overworld",
          0,
          0,
          16,
          new Snapshot.Area(0, 0, 1, 1),
          List.of(
              new SnapshotChunk.Ok(
                  new ChunkPos(0, 0),
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 256), new SnapshotChunk.Run(1, 256 * 15)))));

  /// A deck of four cells from x 2 to x 5, all of them a span.
  private static final Form DECK_CELLS = new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT);

  private static final Form DECK_SPAN = new Form.Span(box(2, 1, 0, 5, 1, 0), "the middle");

  /// A span over no cell that any form of a test sets.
  private static final Form MISSED = new Form.Span(box(9, 3, 9, 9, 3, 9), "x");

  /// A carrier of the whole deck.
  private static final Form CARRIES = new Form.Carrier(new Name("deck"), box(2, 1, 0, 5, 1, 0));

  private static final List<String> OPEN = List.of("deck the middle [2, 3, 4, 5]");

  /// What a test lowers and plans its elements in.
  private record World(
      Box bounds,
      List<Site.Element> slabs,
      Map<String, Set<String>> owns,
      Registry registry,
      StoredSnapshot stored) {
    static final World PLAIN = new World(BOUNDS, List.of(), Map.of(), PlanData.registry());

    World(Box bounds, List<Site.Element> slabs, Map<String, Set<String>> owns, Registry registry) {
      this(bounds, slabs, owns, registry, SNAPSHOT);
    }

    // This world once the plan's writes stand in the one chunk of the plain snapshot.
    World after(CellPlanner.Planned planned) {
      var blocks = new ArrayList<Content>(Collections.nCopies(256, PlanData.STONE));
      blocks.addAll(Collections.nCopies(256 * 15, PlanData.AIR));
      for (WriteCell cell : planned.cells()) {
        Position at = cell.at();
        blocks.set(Math.toIntExact((at.y() * 16 + at.z()) * 16 + at.x()), cell.to());
      }

      List<Content> palette = blocks.stream().distinct().toList();
      // Adjacent runs of a chunk hold different blocks.
      var runs = new ArrayList<SnapshotChunk.Run>();
      for (Content block : blocks) {
        int index = palette.indexOf(block);
        long count = 1;
        if (!runs.isEmpty() && runs.getLast().paletteIndex() == index) {
          count += runs.removeLast().count();
        }
        runs.add(new SnapshotChunk.Run(index, count));
      }
      var built =
          new StoredSnapshot(
              "minecraft:overworld",
              0,
              0,
              16,
              new Snapshot.Area(0, 0, 1, 1),
              List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));

      return new World(bounds, slabs, owns, registry, built);
    }

    private Site site(List<Site.Extension> elements) {
      return new Site("minecraft:overworld", bounds, slabs, elements, List.of(), List.of(), owns);
    }

    Map<String, Lowered> lower(
        List<Site.Extension> elements, Map<String, Cause> failures, Registration... kinds) {
      var inputs =
          new Lowering.Inputs(site(elements), stored, registry, Map.of(), Map.of(), Map.of());

      var lowered = new TreeMap<String, Lowered>();
      for (Lowered element : Lowering.lower(List.of(kinds), inputs, failures)) {
        lowered.put(element.element().name(), element);
      }

      return lowered;
    }

    // What the elements of the kind `deck` lower to, each with the forms of its entry.
    Map<String, Lowered> lower(Map<String, List<Form>> forms) {
      var elements = new ArrayList<Site.Extension>();
      forms.keySet().stream().sorted().forEach(name -> elements.add(element(name, "deck")));

      return lower(elements, Map.of(), kind("deck", e -> forms.get(e.name().text())));
    }

    CellPlanner.Planned plan(
        Map<String, Lowered> lowered, Rules rules, Reports reports, Set<Position> claimed) {
      var site = site(lowered.values().stream().map(Lowered::element).toList());

      return CellPlanner.plan(
          new CellPlanner.SiteInput(site, List.copyOf(lowered.values()), claimed),
          new CellPlanner.Stored(stored, registry),
          FamilyDeclarations.NONE,
          new CellPlanner.Declared(Conditions.NONE, rules, reports));
    }

    // The plan of what the elements of the kind `deck` lower to, each with the forms of its entry.
    CellPlanner.Planned plan(Map<String, List<Form>> forms) {
      return plan(lower(forms), Rules.NONE, Reports.NONE, Set.of());
    }
  }

  private static Role role(String name, SpatialClass spatialClass) {
    return new Role(new RoleName("spans:" + name), spatialClass, Scope.UNSCOPED);
  }

  private static Part part(Role role, String block) {
    return Part.of(role, "a", new BlockState("minecraft:" + block, Map.of()));
  }

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  // The one cell at x 9, where the carriers of these tests stand.
  private static Box pierCell(long y) {
    return box(9, y, 0, 9, y, 0);
  }

  private static Site.Extension element(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static Site.Extension element(String name, String kind) {
    return element(name, kind, Map.of());
  }

  // The members of an element that names the deck.
  private static Map<String, Site.MemberValue> namingTheDeck() {
    return Map.of("over", new Site.MemberValue.ElementValue("deck"));
  }

  private static Registration kind(String name, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    for (Role role : List.of(BODY, SHELL, SURFACE, OVERLAY, EARTH)) {
      roles.put(role.name().text(), role);
    }

    return new Registration(
        name, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  // A kind that reads the composed facet of the bodies of the element `on` names and sets a stone
  // cell in the layer 2 above each of its cells from x 2 to x 5 in the layer 1.
  private static Registration reading(String name) {
    var roles = new TreeMap<String, Role>(Map.of(BODY.name().text(), BODY));
    Lowerer lowerer =
        element -> {
          Facet facet = element.composedFacet(ON, BODY.name());
          var forms = new ArrayList<Form>();
          for (long x = 2; x <= 5; x++) {
            if (facet.sets(new Position(x, 1, 0))) {
              forms.add(new Form.Solid(box(x, 2, 0, x, 2, 0), STONE));
            }
          }

          return forms;
        };

    return new Registration(
        name,
        COMPONENT,
        List.of(new Member(ON, Member.Type.ELEMENT)),
        List.of(),
        List.of(new Read.OfComposedFacet(ON, BODY.name())),
        new Lowers.Forms(lowerer),
        roles);
  }

  private static Registration refusing(String name) {
    return kind(
        name,
        element -> {
          throw new LoweringRefusal("no");
        });
  }

  private static List<Finding> uncarried(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .filter(finding -> finding.code() == Code.PHYSICAL_UNCARRIED_SPAN)
        .toList();
  }

  // Each finding of an uncarried span as the element, the label, and the x of each listed cell.
  private static List<String> open(CellPlanner.Planned planned) {
    var open = new ArrayList<String>();
    for (Finding finding : uncarried(planned)) {
      var named = assertInstanceOf(Finding.Named.class, finding);
      assertEquals(Cause.UNCARRIED, named.cause());
      List<Long> xs =
          named.cells().listed().stream()
              .map(cell -> assertInstanceOf(FindingCells.Cell.class, cell).x())
              .map(Number::longValue)
              .toList();
      open.add(named.name() + " " + named.reason() + " " + xs);
    }

    return open;
  }

  private static List<String> open(World world, Map<String, Lowered> lowered) {
    return open(world.plan(lowered, Rules.NONE, Reports.NONE, Set.of()));
  }

  private static List<String> open(Map<String, List<Form>> forms) {
    return open(World.PLAIN, World.PLAIN.lower(forms));
  }

  // Each finding of a span over no cell as the element and the label.
  private static List<String> empty(CellPlanner.Planned planned) {
    var empty = new ArrayList<String>();
    for (Finding finding : planned.findings()) {
      if (finding.code() == Code.PHYSICAL_EMPTY_SPAN) {
        var named = assertInstanceOf(Finding.Named.class, finding);
        assertEquals(Cause.NO_CELLS, named.cause());
        assertEquals(FindingCells.NONE, named.cells());
        empty.add(named.name() + " " + named.reason());
      }
    }

    return empty;
  }

  // The labels of the lowered element's spans that hold none of its cells.
  private static Set<String> emptyLabels(Lowered lowered) {
    return assertInstanceOf(Lowered.Composed.class, lowered).carrying().empty();
  }

  // The uncarried spans of a design with no span over no cell, which must be the same over the
  // plain world and once the plan is applied to it.
  private static List<String> beforeAndAfter(Map<String, List<Form>> forms) {
    return beforeAndAfter(World.PLAIN, forms);
  }

  private static List<String> beforeAndAfter(World world, Map<String, List<Form>> forms) {
    CellPlanner.Planned before = world.plan(forms);
    CellPlanner.Planned after = world.after(before).plan(forms);

    assertNotEquals(List.of(), before.cells());
    assertEquals(List.of(), empty(before));
    assertEquals(List.of(), empty(after));
    assertEquals(open(before), open(after));

    return open(after);
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  private static Lowered deck(World world, Form... forms) {
    return world.lower(Map.of("deck", List.of(forms))).get("deck");
  }

  private static Set<Cause> causes(Form... forms) {
    return causes(deck(World.PLAIN, forms));
  }

  @Test
  void aCellOfASpanThatAnotherElementTakesAsksForNothing() {
    // The cover's body takes x 3 and x 4 from the deck's envelope.
    var deck = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT_SHELL), DECK_SPAN);
    var cover = List.<Form>of(new Form.Solid(box(3, 1, 0, 4, 1, 0), STONE));

    assertEquals(List.of("deck the middle [2, 5]"), open(Map.of("cover", cover, "deck", deck)));
  }

  @Test
  void aSpanWhoseEveryCellAnotherElementTakesHasNoFinding() {
    var deck = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT_SHELL), DECK_SPAN);
    var cover = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), STONE));

    assertEquals(List.of(), open(Map.of("cover", cover, "deck", deck)));
  }

  @Test
  void aLaneLaidOverTheWholeOfADeckLeavesTheSpanToBeCarried() {
    // The lane's overlay takes each cell and the deck's surface co-owns it.
    var deck =
        List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), part(SURFACE, "stone")), DECK_SPAN);
    var lane = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), part(OVERLAY, "dirt")));

    assertEquals(OPEN, open(Map.of("deck", deck, "lane", lane)));
  }

  @Test
  void aCellOfOneContentInTwoElementsIsAskedWhateverTheirNames() {
    // Equal envelopes give the cell to the first by name, which is the deck or the other.
    var deck = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT_SHELL), DECK_SPAN);
    var wall = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT_SHELL));

    assertEquals(OPEN, open(Map.of("a_wall", wall, "deck", deck)));
    assertEquals(OPEN, open(Map.of("deck", deck, "z_wall", wall)));
    // Yielding earth of one content goes to the first by name alone too.
    var soil = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), yielding("dirt")), DECK_SPAN);
    var more = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), yielding("dirt")));
    assertEquals(OPEN, open(Map.of("a_wall", more, "deck", soil)));
  }

  private static Part yielding(String block) {
    return Part.earth(
        EARTH, "a", new BlockState("minecraft:" + block, Map.of()), Firmness.YIELDING);
  }

  @Test
  void aCellThatAnotherElementTakesByNameWithAnotherContentIsNotAsked() {
    var deck = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), yielding("stone")), DECK_SPAN);
    var wall = List.<Form>of(new Form.Solid(box(2, 1, 0, 5, 1, 0), yielding("dirt")));

    assertEquals(List.of(), open(Map.of("a_wall", wall, "deck", deck)));
  }

  @Test
  void aCellSharedWithAnElementHeldOutOfThePlanIsNotAsked() {
    var outside = new Form.Solid(box(20, 0, 0, 20, 0, 0), STONE);
    Box cells = box(2, 1, 0, 5, 1, 0);
    var surface = new Form.Solid(cells, part(SURFACE, "stone"));
    var overlay = new Form.Solid(cells, part(OVERLAY, "dirt"));

    // The deck co-owns the lane's cells, and then owns cells that the lane co-owns.
    var under = List.<Form>of(surface, DECK_SPAN);
    assertEquals(List.of(), open(Map.of("deck", under, "lane", List.of(overlay, outside))));
    var over = List.<Form>of(overlay, DECK_SPAN);
    assertEquals(List.of(), open(Map.of("deck", over, "lane", List.of(surface, outside))));
  }

  @Test
  void aCellWithNoOwnerIsNotAsked() {
    var deck =
        List.<Form>of(
            new Form.Solid(box(2, 1, 0, 3, 1, 0), DIRT),
            new Form.Clear(box(4, 1, 0, 5, 1, 0)),
            DECK_SPAN);

    assertEquals(List.of("deck the middle [2, 3]"), open(Map.of("deck", deck)));
  }

  // The findings where the deck stands beside a `pier` of the forms and a carrier of the whole
  // deck, with the other elements given.
  private static List<String> beside(World world, List<Form> pier, Map<String, List<Form>> others) {
    var forms = new TreeMap<String, List<Form>>(others);
    var carrying = new ArrayList<>(pier);
    carrying.add(CARRIES);
    forms.put("deck", List.of(DECK_CELLS, DECK_SPAN));
    forms.put("pier", carrying);

    return open(world, world.lower(forms));
  }

  private static List<String> beside(Form... pier) {
    return beside(World.PLAIN, List.of(pier), Map.of());
  }

  @Test
  void aCarrierThatOnlyClearsCellsDoesNotCount() {
    assertEquals(List.of(), beside(new Form.Solid(pierCell(1), STONE)));
    assertEquals(OPEN, beside(new Form.Clear(pierCell(1))));
    assertEquals(OPEN, beside(new Form.Solid(pierCell(1), part(BODY, "air"))));
  }

  @Test
  void aCarrierWhoseOwnsBlockDropsEveryPartDoesNotCount() {
    var owns = Map.of("pier", Set.of(SHELL.name().text()));
    var world = new World(BOUNDS, List.of(), owns, PlanData.registry());
    var pier =
        List.<Form>of(new Form.Solid(pierCell(1), STONE), new Form.Clear(box(10, 1, 0, 10, 1, 0)));

    assertEquals(OPEN, beside(world, pier, Map.of()));
  }

  @Test
  void aCarrierWhoseEveryBlockAnotherElementReplacesDoesNotCount() {
    // A body takes the cell from the pier's envelope.
    var shell = List.<Form>of(new Form.Solid(pierCell(1), DIRT_SHELL));
    var body = Map.of("hole", List.<Form>of(new Form.Solid(pierCell(1), STONE)));
    assertEquals(OPEN, beside(World.PLAIN, shell, body));

    // An overlay takes it from the pier's surface, which co-owns the cell and has no block there.
    var surface = List.<Form>of(new Form.Solid(pierCell(1), part(SURFACE, "dirt")));
    var paint = List.<Form>of(new Form.Solid(pierCell(1), part(OVERLAY, "stone")));
    assertEquals(OPEN, beside(World.PLAIN, surface, Map.of("paint", paint)));
  }

  @Test
  void aCarrierOfOneContentWithAnotherElementCountsWhateverTheirNames() {
    var shell = List.<Form>of(new Form.Solid(pierCell(1), DIRT_SHELL));

    assertEquals(List.of(), beside(World.PLAIN, shell, Map.of("a_wall", shell)));
    assertEquals(List.of(), beside(World.PLAIN, shell, Map.of("z_wall", shell)));
  }

  @Test
  void aGuardedCarrierStillCountsOverTheBuiltWorld() {
    // The snapshot holds stone where the guard fills air alone, as it does once the pier is built.
    Form guard = new Form.GuardedSolid(pierCell(0), STONE, List.of("minecraft:air"));

    assertEquals(List.of(), beside(guard));
    // The cell it leaves is not the pier's where its own clear or another element takes it.
    assertEquals(OPEN, beside(guard, new Form.Clear(pierCell(0))));
    var hole = Map.of("hole", List.<Form>of(new Form.Solid(pierCell(0), DIRT)));
    assertEquals(OPEN, beside(World.PLAIN, List.of(guard), hole));
    // Nor where its own form sets the cell and loses it to an element held out of the plan.
    var outside = new Form.Solid(box(20, 0, 0, 20, 0, 0), STONE);
    var far = Map.of("far", List.<Form>of(new Form.Solid(pierCell(0), STONE), outside));
    var shell = new Form.Solid(pierCell(0), DIRT_SHELL);
    assertEquals(OPEN, beside(World.PLAIN, List.of(guard, shell), far));
  }

  @Test
  void aSpanOverAGuardedSolidIsAskedBeforeAndAfterItsBlocksStand() {
    Form guard = new Form.GuardedSolid(box(2, 1, 0, 5, 1, 0), DIRT, List.of("minecraft:air"));

    assertEquals(OPEN, beforeAndAfter(Map.of("deck", List.of(guard, DECK_SPAN))));
  }

  @Test
  void aSpanOverColumnsAloneStillHoldsACellOnceTheyStand() {
    Form columns = new Form.Columns(box(2, 1, 0, 5, 1, 0), DIRT, List.of());
    var forms = Map.of("deck", List.of(columns, DECK_SPAN));

    CellPlanner.Planned before = World.PLAIN.plan(forms);
    CellPlanner.Planned after = World.PLAIN.after(before).plan(forms);

    assertEquals(OPEN, open(before));
    // Columns set nothing once their blocks stand, and the span is not empty for that.
    assertEquals(List.of(), open(after));
    assertEquals(List.of(), empty(before));
    assertEquals(List.of(), empty(after));
  }

  // Three cells of columns at x 9, from y 3 down to the floor.
  private static Form pierColumns(Part part) {
    return new Form.Columns(box(9, 1, 0, 9, 3, 0), part, List.of());
  }

  // The deck beside a `pier` of the columns that carries it.
  private static Map<String, List<Form>> deckBeside(Form columns) {
    return Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", List.of(columns, CARRIES));
  }

  private static Map<String, List<Form>> deckOnColumns(Part part) {
    return deckBeside(pierColumns(part));
  }

  // One cell of columns in the floor, where they find ground at once and set nothing.
  private static Form floorColumns(Part part) {
    return new Form.Columns(pierCell(0), part, List.of());
  }

  @Test
  void aCarrierOfColumnsAloneCountsBeforeAndAfterTheyStand() {
    assertEquals(List.of(), beforeAndAfter(deckOnColumns(STONE)));
    assertEquals(List.of(), beforeAndAfter(deckBeside(floorColumns(STONE))));
  }

  @Test
  void aCarrierWhoseOwnsBlockDropsItsColumnsCountsNeitherBeforeNorAfter() {
    var owns = Map.of("pier", Set.of(SHELL.name().text()));
    var world = new World(BOUNDS, List.of(), owns, PlanData.registry());

    assertEquals(OPEN, beforeAndAfter(world, deckOnColumns(STONE)));
  }

  @Test
  void aCarrierOfAirColumnsCountsNeitherBeforeNorAfter() {
    assertEquals(OPEN, beforeAndAfter(deckOnColumns(part(BODY, "air"))));
    assertEquals(OPEN, beforeAndAfter(deckBeside(floorColumns(part(BODY, "air")))));
  }

  @Test
  void aCarrierOfColumnsCountsThoughAnotherElementTakesEveryCellOfThem() {
    // A body takes every cell of the pier's envelope columns.
    var forms = new TreeMap<>(deckOnColumns(DIRT_SHELL));
    forms.put("hole", List.of(new Form.Solid(box(9, 1, 0, 9, 3, 0), STONE)));

    assertEquals(List.of(), beforeAndAfter(forms));
  }

  @Test
  void aCarrierOfColumnsCountsThoughAnotherElementClearsTheirTopCell() {
    // A clear takes a cell of yielding earth, and the columns under it stand.
    var forms = new TreeMap<>(deckOnColumns(yielding("dirt")));
    forms.put("hole", List.of(new Form.Clear(pierCell(3))));

    assertEquals(List.of(), beforeAndAfter(forms));
  }

  @Test
  void aCarrierOfColumnsCountsThoughItsOwnAirTakesTheirTopCell() {
    var columns = pierColumns(part(SHELL, "stone"));
    var top = new Form.Solid(pierCell(3), part(BODY, "air"));
    var pier = List.of(columns, top, CARRIES);

    assertEquals(
        List.of(), beforeAndAfter(Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", pier)));
  }

  @Test
  void aCarrierOfColumnsCountsUnderAnotherElementsBlockThatTheyPass() {
    var passes = List.of("minecraft:grass_block");
    var columns = new Form.Columns(box(9, 1, 0, 9, 3, 0), DIRT_SHELL, passes);
    var forms = new TreeMap<>(deckBeside(columns));
    forms.put("turf", List.of(new Form.Solid(pierCell(3), part(BODY, "grass_block"))));

    assertEquals(List.of(), beforeAndAfter(forms));
  }

  @Test
  void aCarrierOfTwoColumnsCountsThoughAnotherElementClearsOneWhole() {
    var columns = new Form.Columns(box(9, 1, 0, 10, 3, 0), yielding("dirt"), List.of());
    var forms = new TreeMap<>(deckBeside(columns));
    forms.put("hole", List.of(new Form.Clear(box(10, 1, 0, 10, 3, 0))));

    assertEquals(List.of(), beforeAndAfter(forms));
  }

  @Test
  void aCarrierWhoseBoxCoversTheSpansBoxHoldsCellsThatComeAndGo() {
    // The deck gains the cells of its envelope once it and the lane's body both skip them.
    Box cells = box(2, 1, 0, 5, 1, 0);
    var deck = List.of(shellGuard(cells), DECK_SPAN);
    var lane = List.<Form>of(new Form.GuardedSolid(cells, DIRT, List.of("minecraft:air")));
    var bare = Map.of("deck", deck, "lane", lane);
    CellPlanner.Planned before = World.PLAIN.plan(bare);

    assertEquals(List.of(), open(before));
    assertEquals(OPEN, open(World.PLAIN.after(before).plan(bare)));

    // The box of `CARRIES` is the span's, for a carrier of columns and for one of a solid.
    var columns = List.of(pierColumns(STONE), CARRIES);
    var solid = List.of(new Form.Solid(pierCell(1), STONE), CARRIES);
    assertEquals(List.of(), beforeAndAfter(Map.of("deck", deck, "lane", lane, "pier", columns)));
    assertEquals(List.of(), beforeAndAfter(Map.of("deck", deck, "lane", lane, "pier", solid)));
  }

  @Test
  void aCarrierOfColumnsCountsThoughAnotherElementReplacesItsCapInsideTheirBox() {
    // A body takes the cap the pier sets over its earth columns, inside their box.
    var cap = new Form.Solid(pierCell(3), DIRT_SHELL);
    var forms = new TreeMap<String, List<Form>>(deckOnColumns(STONE));
    forms.put("pier", List.of(pierColumns(yielding("dirt")), cap, CARRIES));
    forms.put("hole", List.of(new Form.Solid(pierCell(3), STONE)));

    assertEquals(List.of(), beforeAndAfter(forms));
  }

  @Test
  void aGuardedCarrierThatSharesItsCellsCountsBeforeAndAfterItsBlocksStand() {
    Form guard = new Form.GuardedSolid(pierCell(1), DIRT_SHELL, List.of("minecraft:air"));
    var wall = List.<Form>of(new Form.Solid(pierCell(1), DIRT_SHELL));
    var deck = List.of(DECK_CELLS, DECK_SPAN);
    var pier = List.of(guard, CARRIES);

    assertEquals(List.of(), beforeAndAfter(Map.of("a_wall", wall, "deck", deck, "pier", pier)));
    assertEquals(List.of(), beforeAndAfter(Map.of("deck", deck, "pier", pier, "z_wall", wall)));
  }

  @Test
  void aGuardedFillOfAirCarriesNothing() {
    // The guard clears the stone in layer 0, and then finds nothing to clear.
    Form guard = new Form.GuardedSolid(pierCell(0), part(BODY, "air"), List.of("minecraft:stone"));
    var forms = Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", List.of(guard, CARRIES));

    assertEquals(OPEN, beforeAndAfter(forms));
  }

  @Test
  void aCellInConflictIsNotOneAGuardLeaves() {
    // The guard finds the stone it fills, and two elements conflict over the cell.
    Form guard = new Form.GuardedSolid(pierCell(0), STONE, List.of("minecraft:air"));
    var wall = List.<Form>of(new Form.Solid(pierCell(0), STONE));
    var post = List.<Form>of(new Form.Solid(pierCell(0), DIRT));

    assertEquals(OPEN, beside(World.PLAIN, List.of(guard), Map.of("post", post, "wall", wall)));
  }

  @Test
  void aGuardKeepsNoCellItSkips() {
    Box skipped = box(2, 0, 0, 5, 0, 0);
    Form guard = new Form.GuardedSolid(skipped, DIRT, List.of("minecraft:air"));

    var lowered = assertInstanceOf(Lowered.Composed.class, deck(World.PLAIN, guard));

    assertEquals(
        new Lowered.GuardedFill(
            false,
            true,
            List.of(new Lowered.Guard(skipped, "minecraft:dirt", Lowered.Standing.STRUCTURE))),
        lowered.guardedFill());
  }

  // An envelope guard of dirt, which fills air.
  private static Form shellGuard(Box box) {
    return new Form.GuardedSolid(box, DIRT_SHELL, List.of("minecraft:air"));
  }

  // The deck beside a `pier` that is a guard of envelope dirt and carries it, and a `wall` of the
  // part in the pier's cell.
  private static Map<String, List<Form>> besideAWall(Part part) {
    return Map.of(
        "deck",
        List.of(DECK_CELLS, DECK_SPAN),
        "pier",
        List.of(shellGuard(pierCell(1)), CARRIES),
        "wall",
        List.of(new Form.Solid(pierCell(1), part)));
  }

  @Test
  void aSpanCellSetAboveItsGuardsStandingIsNotAskedBeforeOrAfterItsBlocksStand() {
    // Another element's body of the same dirt stands over two cells of the deck's envelope.
    var lane = List.<Form>of(new Form.Solid(box(3, 1, 0, 4, 1, 0), DIRT));
    var deck = List.of(shellGuard(box(2, 1, 0, 5, 1, 0)), DECK_SPAN);

    assertEquals(
        List.of("deck the middle [2, 5]"), beforeAndAfter(Map.of("deck", deck, "lane", lane)));
  }

  @Test
  void aGuardedCarrierWhoseCellStandsAboveItCarriesNeitherBeforeNorAfterItsBlocksStand() {
    assertEquals(OPEN, beforeAndAfter(besideAWall(DIRT)));
  }

  @Test
  void aGuardedCarrierWhoseCellStandsLevelWithItCarriesBeforeAndAfterItsBlocksStand() {
    assertEquals(List.of(), beforeAndAfter(besideAWall(DIRT_SHELL)));
  }

  // The world with a `cells` element of dirt over the box.
  private static World withDirt(Box box) {
    var slab =
        new Site.Element("slab", new Place.Position("slab.ae", 1, 7), box, "minecraft:dirt", false);

    return new World(BOUNDS, List.of(slab), Map.of(), PlanData.registry());
  }

  @Test
  void aSpanCellThatACellsElementSetsAboveItsGuardIsNotAsked() {
    var deck = Map.of("deck", List.of(shellGuard(box(2, 1, 0, 5, 1, 0)), DECK_SPAN));

    assertEquals(
        List.of("deck the middle [2, 5]"), beforeAndAfter(withDirt(box(3, 1, 0, 4, 1, 0)), deck));
  }

  @Test
  void aGuardedCarrierWhoseCellACellsElementSetsAboveItDoesNotCarry() {
    var forms =
        Map.of(
            "deck",
            List.of(DECK_CELLS, DECK_SPAN),
            "pier",
            List.of(shellGuard(pierCell(1)), CARRIES));

    assertEquals(OPEN, beforeAndAfter(withDirt(pierCell(1)), forms));
  }

  @Test
  void anElementReadsAndStandsOnAnElementWithASpanOverNoCell() {
    var elements =
        List.of(
            element("deck", "deck"),
            element("rail", "rail", Map.of("on", new Site.MemberValue.ElementValue("deck"))));

    var lowered =
        World.PLAIN.lower(
            elements, Map.of(), kind("deck", e -> List.of(DECK_CELLS, MISSED)), reading("rail"));
    var planned = World.PLAIN.plan(lowered, Rules.NONE, Reports.NONE, Set.of());

    assertEquals(4, assertInstanceOf(Lowered.Composed.class, lowered.get("rail")).cells().size());
    assertEquals(List.of("deck x"), empty(planned));
    assertEquals(List.of(Code.PHYSICAL_EMPTY_SPAN), codes(planned));
  }

  // The findings where a second element, whose members are those given, is refused.
  private static List<String> besideARefused(Map<String, Site.MemberValue> members) {
    return open(
        World.PLAIN,
        World.PLAIN.lower(
            List.of(element("deck", "deck"), element("pier", "pier", members)),
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            refusing("pier")));
  }

  @Test
  void aFailedElementNamesTheDeckThroughAListAndThroughARecord() {
    assertEquals(OPEN, besideARefused(Map.of()));
    assertEquals(List.of(), besideARefused(namingTheDeck()));
    assertEquals(
        List.of(),
        besideARefused(Map.of("over", new Site.MemberValue.ElementsValue(List.of("deck")))));
    assertEquals(
        List.of(),
        besideARefused(
            Map.of("rows", new Site.MemberValue.RecordsValue(List.of(namingTheDeck())))));
    assertEquals(
        List.of(),
        besideARefused(
            Map.of(
                "rows",
                new Site.MemberValue.RecordsValue(
                    List.of(
                        Map.of("over", new Site.MemberValue.ElementsValue(List.of("deck"))))))));
  }

  @Test
  void anElementThatAFailedElementNamesStillCarriesOthers() {
    // The pier has a span that nothing carries and carries the deck.
    var pier =
        List.<Form>of(
            new Form.Solid(pierCell(1), STONE), new Form.Span(pierCell(1), "pier"), CARRIES);
    var names = Map.<String, Site.MemberValue>of("over", new Site.MemberValue.ElementValue("pier"));
    var elements =
        List.of(element("deck", "deck"), element("pier", "pier"), element("post", "post", names));

    var lowered =
        World.PLAIN.lower(
            elements,
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            kind("pier", e -> pier),
            refusing("post"));

    assertEquals(List.of(), open(World.PLAIN, lowered));
  }

  @Test
  void anElementWhoseSolvedDataIsStaleFailsAndSoNamesTheDeck() {
    var lowered =
        World.PLAIN.lower(
            List.of(element("deck", "deck"), element("pier", "deck", namingTheDeck())),
            Map.of("pier", Cause.STALE),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)));

    assertInstanceOf(Lowered.Unresolved.class, lowered.get("pier"));
    assertEquals(List.of(), open(World.PLAIN, lowered));
  }

  // The deck beside a `pier` whose one cell is of the block, whose members are those given and
  // whose spans and carriers are those given, each span over none of its cells.
  private static Map<String, Lowered> besidePier(
      String block, Map<String, Site.MemberValue> members, Form... forms) {
    var empty = new TreeSet<String>();
    for (Form form : forms) {
      if (form instanceof Form.Span span) {
        empty.add(span.label());
      }
    }
    var lowered = World.PLAIN.lower(Map.of("deck", List.of(DECK_CELLS, DECK_SPAN)));
    var owner = new PlanCell.Owner("pier", new PlanCell.Role("spans:body", "body", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        new Position(9, 1, 0),
        new Lowered.SetCell(
            block, Map.of(), Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));
    lowered.put(
        "pier",
        new Lowered.Composed(
            element("pier", "pier", members),
            cells,
            false,
            new TreeSet<>(Coordinates.BOTTOM_UP),
            false,
            Lowered.GuardedFill.NONE,
            false,
            false,
            Lowered.Carrying.of(List.of(forms), _ -> true, empty)));

    return lowered;
  }

  private static Form.Carrier carriesTheDeck() {
    return new Form.Carrier(new Name("deck"), box(2, 1, 0, 5, 1, 0));
  }

  @Test
  void anElementWhoseCellsCannotBePlannedFails() {
    var carried = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());
    assertEquals(List.of(), open(World.PLAIN, carried));

    // A block the registry does not list is `AE5001`: the carrier no longer counts, and a member
    // that names the deck silences its finding.
    var unlisted = besidePier("test:unlisted", Map.of(), carriesTheDeck());
    assertEquals(OPEN, open(World.PLAIN, unlisted));
    var naming = besidePier("test:unlisted", namingTheDeck(), carriesTheDeck());
    assertEquals(List.of(), open(World.PLAIN, naming));
  }

  @Test
  void anElementThatLosesAClaimFails() {
    var lowered = besidePier("minecraft:dirt", namingTheDeck());
    var claimed = Set.of(new Position(9, 1, 0));

    var planned = World.PLAIN.plan(lowered, Rules.NONE, Reports.NONE, claimed);

    assertEquals(OPEN, open(World.PLAIN, lowered));
    assertTrue(causesOfCells(planned).contains(Cause.CLAIMED));
    assertEquals(List.of(), open(planned));
  }

  @Test
  void anElementThatLeavesHalfABlockAloneFails() {
    var world = new World(BOUNDS, List.of(), Map.of(), PlanData.supported());
    var grass = Part.of(BODY, "a", new BlockState("minecraft:tall_grass", Map.of("half", "lower")));
    var lowered =
        world.lower(
            List.of(element("deck", "deck"), element("pier", "pier", namingTheDeck())),
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            kind("pier", e -> List.of(new Form.Solid(pierCell(1), grass))));

    var planned = world.plan(lowered, Rules.NONE, Reports.NONE, Set.of());

    assertTrue(causesOfCells(planned).contains(Cause.LONE_HALF));
    assertEquals(List.of(), open(planned));
  }

  private static List<Cause> causesOfCells(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .filter(finding -> finding.code() == Code.PLAN_CELLS)
        .map(Finding::cause)
        .toList();
  }

  // A rule of the kind `pier` that reads a setting the site does not write.
  private static Rules refusingRule() {
    return refusingRule("pier");
  }

  // A rule that refuses every element of the kind, for a setting that the site does not give.
  private static Rules refusingRule(String kind) {
    Rule reads =
        (element, view) -> {
          element.setting(RADIUS).integer();
          return List.of();
        };

    return new Rules(
        List.of(
            new Rules.Registered(
                COMPONENT, kind, "reads", 1, reads, List.of(), List.of(), List.of())),
        ElementData.raw(Map.of()),
        UNSET_RADIUS);
  }

  private static List<Code> codes(CellPlanner.Planned planned) {
    return planned.findings().stream().map(Finding::code).sorted().toList();
  }

  @Test
  void anElementARuleRefusesForASettingFailsAfterItsCarriersWereCounted() {
    var rules = refusingRule();
    var carried = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());
    var naming = besidePier("minecraft:dirt", namingTheDeck(), carriesTheDeck());

    var alone = World.PLAIN.plan(carried, rules, Reports.NONE, Set.of());

    assertEquals(List.of(Code.SETTING, Code.PHYSICAL_UNCARRIED_SPAN), codes(alone));
    assertEquals(OPEN, open(alone));
    assertEquals(List.of(), open(World.PLAIN.plan(naming, rules, Reports.NONE, Set.of())));
  }

  @Test
  void anElementAReportRefusesForASettingFailsToo() {
    ReportContributor reads =
        (element, planned) -> {
          element.setting(RADIUS).integer();
          return new Report.Str("read");
        };
    var reports =
        new Reports(
            List.of(
                new Reports.Registered(
                    COMPONENT, "pier", "radius", reads, List.of(), List.of(), List.of())),
            ElementData.raw(Map.of()),
            UNSET_RADIUS);
    var carried = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());

    var planned = World.PLAIN.plan(carried, Rules.NONE, reports, Set.of());

    assertEquals(List.of(Code.SETTING, Code.PHYSICAL_UNCARRIED_SPAN), codes(planned));
    assertEquals(OPEN, open(planned));
  }

  @Test
  void anElementARuleRefusesHasNoFindingOfItsSpanOverNoCell() {
    var lowered = besidePier("minecraft:dirt", Map.of(), MISSED);

    assertEquals(
        List.of("pier x"), empty(World.PLAIN.plan(lowered, Rules.NONE, Reports.NONE, Set.of())));
    assertEquals(
        List.of(), empty(World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of())));
  }

  @Test
  void anElementThatAFailedElementNamesStillHasItsSpanOverNoCell() {
    var lowered =
        World.PLAIN.lower(
            List.of(element("deck", "deck"), element("pier", "pier", namingTheDeck())),
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN, MISSED)),
            refusing("pier"));

    var planned = World.PLAIN.plan(lowered, Rules.NONE, Reports.NONE, Set.of());

    assertEquals(List.of("deck x"), empty(planned));
    assertEquals(List.of(), open(planned));
  }

  @Test
  void theSecondJudgingAfterARefusalKeepsTheFirstFailures() {
    // The post names the deck and is refused by its lowerer, and the pier later by its rule.
    var lowered =
        World.PLAIN.lower(
            List.of(element("deck", "deck"), element("post", "post", namingTheDeck())),
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            refusing("post"));
    lowered.put("pier", besidePier("minecraft:dirt", Map.of()).get("pier"));

    var planned = World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of());

    assertEquals(List.of(Code.LOWERING, Code.SETTING), codes(planned));
  }

  @Test
  void judgingAgainAfterARefusalLeavesOneFindingOfAnUncarriedSpan() {
    // Nothing carries the deck when a rule refuses the pier beside it.
    var lowered = besidePier("minecraft:dirt", Map.of());

    var planned = World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of());

    assertEquals(List.of(Code.SETTING, Code.PHYSICAL_UNCARRIED_SPAN), codes(planned));
  }

  @Test
  void aCarrierHeldOutOfThePlanDoesNotCountAndSilencesNothing() {
    // The pier and the post are both bodies at x 9, of two blocks, so both are held out. The pier
    // still has the stone under it, which its guard leaves.
    var guard = new Form.GuardedSolid(pierCell(0), STONE, List.of("minecraft:air"));
    var pier = List.of(new Form.Solid(pierCell(1), STONE), guard, CARRIES);
    var post = List.<Form>of(new Form.Solid(pierCell(1), DIRT));
    var forms = Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", pier, "post", post);

    assertEquals(OPEN, open(forms));
  }

  @Test
  void aSpanOverADroppedFormWhoseBlocksStandIsNotEmpty() {
    // The deck drops its envelope, and both forms of it set nothing over the stone of the floor.
    var owns = Map.of("deck", Set.of(BODY.name().text()));
    var world = new World(BOUNDS, List.of(), owns, PlanData.registry());
    Box guarded = box(2, 0, 0, 5, 0, 0);
    Box columns = box(2, 0, 1, 5, 0, 1);
    var guard = new Form.GuardedSolid(guarded, DIRT_SHELL, List.of("minecraft:air"));
    var lowered =
        deck(
            world,
            DECK_CELLS,
            guard,
            new Form.Columns(columns, DIRT_SHELL, List.of()),
            new Form.Span(guarded, "guard"),
            new Form.Span(columns, "columns"));

    assertEquals(Set.of(), emptyLabels(lowered));
  }

  @Test
  void anElementHeldForAConflictHasNoSpanOfItsOwnJudged() {
    // The deck and the wall are bodies of two blocks at x 5.
    var deck = List.of(DECK_CELLS, DECK_SPAN, MISSED);
    var wall = List.<Form>of(new Form.Solid(box(5, 1, 0, 5, 1, 0), STONE));

    var planned =
        World.PLAIN.plan(
            World.PLAIN.lower(Map.of("deck", deck, "wall", wall)),
            Rules.NONE,
            Reports.NONE,
            Set.of());

    assertTrue(codes(planned).contains(Code.CONFLICT));
    assertEquals(List.of(), open(planned));
    assertEquals(List.of(), empty(planned));
  }

  @Test
  void aFindingListsTheLowestCellsUpToTheCapAndCountsTheRest() {
    var cells = box(0, 1, 0, 15, 1, 2);
    var deck =
        List.<Form>of(
            new Form.Solid(cells, DIRT),
            new Form.Span(cells, "b"),
            new Form.Span(box(0, 1, 0, 0, 1, 0), "a"));

    var findings =
        uncarried(
            World.PLAIN.plan(
                World.PLAIN.lower(Map.of("deck", deck)), Rules.NONE, Reports.NONE, Set.of()));

    var first = assertInstanceOf(Finding.Named.class, findings.get(0));
    var second = assertInstanceOf(Finding.Named.class, findings.get(1));
    assertEquals(2, findings.size());
    assertEquals("a", first.reason());
    assertEquals(1, first.cells().listed().size());
    assertEquals(0, first.cells().omitted());
    assertEquals("b", second.reason());
    assertEquals(FindingCells.CAP, second.cells().listed().size());
    assertEquals(48 - FindingCells.CAP, second.cells().omitted());
    assertEquals(new FindingCells.Cell(0, 1, 0), second.cells().listed().getFirst());
    assertEquals(new FindingCells.Cell(15, 1, 0), second.cells().listed().getLast());
  }

  @Test
  void anElementRefusedByItsLoweringHasNoFindingOfItsSpanOverNoCell() {
    var terminal = new Form.Terminal(new Position(12, 1, 12), Side.EAST);

    assertEquals(Set.of("x"), emptyLabels(deck(World.PLAIN, DECK_CELLS, MISSED)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(DECK_CELLS, MISSED, terminal));
    var planned = World.PLAIN.plan(Map.of("deck", List.of(DECK_CELLS, MISSED, terminal)));
    assertEquals(List.of(Code.LOWERING), codes(planned));
    // A part whose role is another component's is refused too.
    var foreign = new Role(new RoleName("other:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var wrong = new Form.Solid(box(2, 2, 0, 2, 2, 0), part(foreign, "dirt"));
    assertEquals(Set.of(Cause.FOREIGN_ROLE), causes(DECK_CELLS, wrong, MISSED));
  }

  @Test
  void anElementStandsOnAMarkOfOneWithASpanOverNoCell() {
    Form mark = new Form.Mark(new Name("end"), new Anchor.At(new Position(6, 1, 0)));
    var on = new Anchor.Named(new Name("deck"), new Name("end"));
    Form next = new Form.Stamp(on, 0, Map.of(new Position(0, 0, 0), DIRT));

    var lowered =
        World.PLAIN.lower(Map.of("deck", List.of(DECK_CELLS, mark, MISSED), "next", List.of(next)));

    assertEquals(Set.of("x"), emptyLabels(lowered.get("deck")));
    assertEquals(Set.of(), emptyLabels(lowered.get("next")));
  }

  @Test
  void aSpanOverNoCellDoesNotHideUnseenGround() {
    // The post stands on the ground below (5, 10, 5), and the slab, which it does not depend on,
    // stands in the way.
    var ground = new Anchor.GroundBelow(new Anchor.At(new Position(5, 10, 5)), List.of());
    Form post = new Form.Stamp(ground, 0, Map.of(new Position(0, 1, 0), DIRT));
    var slab =
        new Site.Element(
            "slab",
            new Place.Position("slab.ae", 1, 7),
            box(5, 3, 5, 5, 3, 5),
            "minecraft:stone",
            false);
    var under = new World(BOUNDS, List.of(slab), Map.of(), PlanData.registry());

    assertEquals(Set.of("x"), emptyLabels(deck(World.PLAIN, post, MISSED)));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(deck(under, post)));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(deck(under, post, MISSED)));
  }

  @Test
  void aCycleIsReportedOfAnElementWithASpanOverNoCell() {
    var end = new Name("end");
    Form mark = new Form.Mark(end, new Anchor.At(new Position(6, 1, 0)));
    Form onNext =
        new Form.Stamp(
            new Anchor.Named(new Name("next"), end), 0, Map.of(new Position(0, 0, 0), DIRT));
    Form onDeck =
        new Form.Stamp(
            new Anchor.Named(new Name("deck"), end), 0, Map.of(new Position(0, 0, 0), DIRT));

    var lowered =
        World.PLAIN.lower(
            Map.of("deck", List.of(onNext, mark, MISSED), "next", List.of(onDeck, mark)));

    assertEquals(Set.of(Cause.CYCLE), causes(lowered.get("deck")));
    assertEquals(Set.of(Cause.CYCLE), causes(lowered.get("next")));
  }

  @Test
  void anElementThatSetsACellOutsideTheSiteIsNotJudged() {
    // The solid reaches from x 14 to x 17, two cells past the bounds.
    var solid = new Form.Solid(box(14, 1, 0, 17, 1, 0), DIRT);

    Lowered deck = deck(World.PLAIN, solid, MISSED);

    assertTrue(assertInstanceOf(Lowered.Composed.class, deck).outside());
    assertEquals(Set.of(), emptyLabels(deck));
  }

  // A world whose site's `owns` block for the deck lists its bodies alone.
  private static World bodiesOnly() {
    var owns = Map.of("deck", Set.of(BODY.name().text()));

    return new World(BOUNDS, List.of(), owns, PlanData.registry());
  }

  @Test
  void aSpanOverADroppedCellOutsideTheSiteHoldsACell() {
    var dropped = new Form.Cells(Map.of(new Position(20, 1, 0), DIRT_SHELL));
    var over = new Form.Span(box(20, 1, 0, 20, 1, 0), "x");
    var beside = new Form.Span(box(21, 1, 0, 21, 1, 0), "x");

    assertEquals(Set.of(), emptyLabels(deck(bodiesOnly(), DECK_CELLS, dropped, over)));
    assertEquals(Set.of("x"), emptyLabels(deck(bodiesOnly(), DECK_CELLS, dropped, beside)));
  }

  // Sweeps of envelope from x 10 to the x given, in order: a fixed profile, a walked one and one
  // keyed at its two ends.
  private static List<Form> sweeps(long to) {
    var path =
        List.<Anchor>of(
            new Anchor.At(new Position(10, 1, 5)), new Anchor.At(new Position(to, 1, 5)));
    var radii = List.of(0L, 0L);
    var profile = List.of(Section.run(0, 0, 0, DIRT_SHELL));
    var keys =
        List.of(
            new Key(
                new org.assemblyengine.extension.api.lowering.Place.Fraction(new Rational(0, 1)),
                profile),
            new Key(
                new org.assemblyengine.extension.api.lowering.Place.Fraction(new Rational(1, 1)),
                profile));

    return List.of(
        new Form.Sweep(path, profile),
        new Form.Sweep(path, radii, Path.Laying.WALKED, profile, List.of()),
        new Form.Sweep(path, radii, Path.Laying.SEGMENTED, List.of(), List.of(), keys, List.of()));
  }

  @Test
  void aSpanIsNotJudgedWhereADroppedSweepLeavesTheSite() {
    var on = new Form.Span(box(12, 1, 5, 13, 1, 5), "on");

    for (Form sweep : sweeps(30)) {
      assertEquals(Set.of(), emptyLabels(deck(bodiesOnly(), DECK_CELLS, sweep, MISSED)));
    }
    for (Form sweep : sweeps(13)) {
      assertEquals(Set.of("x"), emptyLabels(deck(bodiesOnly(), DECK_CELLS, sweep, on, MISSED)));
    }
    // A keyed sweep along a path with more cells than a list holds is not laid at all.
    Form endless = sweeps(Long.MAX_VALUE).getLast();
    assertEquals(Set.of(), emptyLabels(deck(bodiesOnly(), DECK_CELLS, endless, MISSED)));
  }

  @Test
  void aSpanIsStillJudgedBesideDroppedColumnsOverGroundThatCannotBeRead() {
    // The columns stand on a chunk the snapshot does not hold.
    var owns = Map.of("deck", Set.of(BODY.name().text()));
    var world = new World(box(0, 0, 0, 31, 15, 15), List.of(), owns, PlanData.registry());
    var columns = new Form.Columns(box(16, 1, 0, 17, 1, 0), DIRT_SHELL, List.of());

    assertEquals(Set.of("x"), emptyLabels(deck(world, DECK_CELLS, columns, MISSED)));
  }

  @Test
  void theCostOfASpanDoesNotGrowWithItsBox() {
    var everywhere =
        box(
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MIN_VALUE,
            Long.MAX_VALUE,
            Long.MAX_VALUE,
            Long.MAX_VALUE);
    var above =
        box(Long.MIN_VALUE, 5, Long.MIN_VALUE, Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE);
    var holding = new Form.Span(everywhere, "x");
    var missing = new Form.Span(above, "x");

    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> {
          assertEquals(Set.of(), emptyLabels(deck(World.PLAIN, DECK_CELLS, holding)));
          assertEquals(Set.of("x"), emptyLabels(deck(World.PLAIN, DECK_CELLS, missing)));
          Form leaving = sweeps(30).getFirst();
          assertEquals(Set.of(), emptyLabels(deck(bodiesOnly(), leaving, missing)));
          assertEquals(Set.of(), emptyLabels(deck(World.PLAIN, leaving, missing)));
        });
  }

  @Test
  void aCellThatAFormCanSetHoldsASpanWhateverStandsThere() {
    // Each form finds stone in layer 0, where it sets nothing.
    Box ground = box(2, 0, 0, 5, 0, 0);
    var under = new Form.Span(ground, "x");
    var forms =
        List.of(
            new Form.GuardedSolid(ground, DIRT, List.of("minecraft:air")),
            new Form.Columns(ground, DIRT, List.of()),
            new Form.Removal(ground, List.of("minecraft:dirt")));

    assertEquals(Set.of("x"), emptyLabels(deck(World.PLAIN, DECK_CELLS, under)));
    for (Form form : forms) {
      assertEquals(Set.of(), emptyLabels(deck(World.PLAIN, DECK_CELLS, form, under)));
    }
  }

  @Test
  void anElementWhoseGuardCannotReadACellHasNoFindingOfItsSpanOverNoCell() {
    // The guard is inside the bounds, on a chunk the snapshot does not hold.
    var world = new World(box(0, 0, 0, 31, 15, 15), List.of(), Map.of(), PlanData.registry());
    Form guard = new Form.GuardedSolid(box(16, 1, 0, 17, 1, 0), DIRT, List.of("minecraft:air"));

    var planned = world.plan(Map.of("deck", List.of(DECK_CELLS, guard, MISSED)));

    assertTrue(codes(planned).contains(Code.PLAN_CELLS));
    assertEquals(List.of(), empty(planned));
  }

  // Each finding of a shared stretch as the element, the other and the carried element, and the x
  // of each listed cell.
  private static List<String> shared(CellPlanner.Planned planned) {
    var shared = new ArrayList<String>();
    for (Finding finding : planned.findings()) {
      if (finding.code() == Code.PHYSICAL_SHARED_STRETCH) {
        var named = assertInstanceOf(Finding.Named.class, finding);
        assertEquals(Cause.SHARED_STRETCH, named.cause());
        assertEquals(Finding.Standing.WARNING, Finding.Standing.of(named, Set.of()));
        List<Long> xs = named.cells().listed().stream().map(FindingCells.Cell::x).toList();
        shared.add(named.name() + " " + named.reason() + " " + xs);
      }
    }

    return shared;
  }

  private static List<String> shared(Map<String, List<Form>> forms) {
    return shared(World.PLAIN.plan(forms));
  }

  // The findings of the two elements of a pair that share the cells of the deck at these x.
  private static List<String> pair(String first, String second, String xs) {
    return List.of(
        first + " " + second + " on deck " + xs, second + " " + first + " on deck " + xs);
  }

  private static final String WHOLE = "[2, 3, 4, 5]";

  // A bridge of one stone cell beside the deck, at x 9 or the x given, that carries the whole deck.
  private static List<Form> bridge(long x) {
    return List.of(new Form.Solid(box(x, 1, 0, x, 1, 0), STONE), CARRIES);
  }

  // The deck and two bridges that carry it, `east` and `west`, with the forms given.
  private static Map<String, List<Form>> twoBridges(List<Form> east, List<Form> west) {
    return Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "east", east, "west", west);
  }

  // The plan of the deck and two bridges of one design file, `east` and `west`, each with the forms
  // given, of which the later takes every cell that both set.
  private static CellPlanner.Planned copiesInOneFile(World world, List<Form> bridge) {
    var elements = new ArrayList<Site.Extension>();
    elements.add(element("deck", "deck"));
    for (String name : List.of("east", "west")) {
      int line = elements.size();
      var place = new Place.Position("bridges.ae", line, 8);
      elements.add(new Site.Extension(name, place, COMPONENT, "bridge", Map.of(), Map.of()));
    }
    var lowered =
        world.lower(
            elements,
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            kind("bridge", e -> bridge));

    return world.plan(lowered, Rules.NONE, Reports.NONE, Set.of());
  }

  @Test
  void aCopyInOneFileThatTakesEveryCellGetsTheFindingToo() {
    var planned = copiesInOneFile(World.PLAIN, bridge(9));

    assertEquals(
        List.of(Code.PHYSICAL_SHARED_STRETCH, Code.PHYSICAL_SHARED_STRETCH), codes(planned));
    assertEquals(pair("east", "west", WHOLE), shared(planned));
  }

  @Test
  void twoGuardedCopiesGetTheFindingBeforeAndAfterTheirBlocksStand() {
    Form guard = new Form.GuardedSolid(pierCell(2), STONE, List.of("minecraft:air"));
    var bridge = List.of(guard, CARRIES);

    CellPlanner.Planned before = copiesInOneFile(World.PLAIN, bridge);
    CellPlanner.Planned after = copiesInOneFile(World.PLAIN.after(before), bridge);

    assertEquals(pair("east", "west", WHOLE), shared(before));
    assertEquals(pair("east", "west", WHOLE), shared(after));
    // Once the block stands, both guards skip it and neither copy sets a cell.
    assertEquals(2, codes(after).stream().filter(code -> code == Code.PLAN_FILL_SKIPPED).count());
  }

  @Test
  void aGuardedBridgeOverUnknownBlocksIsFailedAndClaimsNothing() {
    // The guards are in a second chunk that the snapshot does not hold.
    var chunks =
        List.of(
            SNAPSHOT.chunks().getFirst(),
            new SnapshotChunk.Missing(new ChunkPos(1, 0), ChunkStatus.UNGENERATED));
    var stored =
        new StoredSnapshot("minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 2, 1), chunks);
    var world =
        new World(box(0, 0, 0, 31, 15, 15), List.of(), Map.of(), PlanData.registry(), stored);
    Form guard = new Form.GuardedSolid(box(20, 2, 0, 20, 2, 0), STONE, List.of("minecraft:air"));

    CellPlanner.Planned planned = copiesInOneFile(world, List.of(guard, CARRIES));

    assertEquals(List.of(Cause.UNKNOWN_CONTENT, Cause.UNKNOWN_CONTENT), causesOfCells(planned));
    assertEquals(List.of(), shared(planned));
  }

  @Test
  void twoCopiesInTwoFilesAreHeldOutAndBothGetTheFinding() {
    var planned = World.PLAIN.plan(twoBridges(bridge(9), bridge(9)));

    assertEquals(
        List.of(
            Code.CONFLICT,
            Code.CONFLICT,
            Code.PHYSICAL_UNCARRIED_SPAN,
            Code.PHYSICAL_SHARED_STRETCH,
            Code.PHYSICAL_SHARED_STRETCH),
        codes(planned));
    assertEquals(pair("east", "west", WHOLE), shared(planned));
  }

  @Test
  void aDeckHeldForAConflictHasNoStretchJudged() {
    var forms = new TreeMap<>(twoBridges(bridge(9), bridge(10)));
    forms.put("wall", List.of(new Form.Solid(box(5, 1, 0, 5, 1, 0), STONE)));

    var planned = World.PLAIN.plan(forms);

    assertTrue(codes(planned).contains(Code.CONFLICT));
    assertEquals(List.of(), shared(planned));
  }

  @Test
  void anElementOfColumnsAloneClaimsBeforeAndAfterTheyStand() {
    var more = new Form.Columns(box(10, 1, 0, 10, 3, 0), STONE, List.of());
    var forms = twoBridges(List.of(pierColumns(STONE), CARRIES), List.of(more, CARRIES));

    CellPlanner.Planned before = World.PLAIN.plan(forms);
    CellPlanner.Planned after = World.PLAIN.after(before).plan(forms);

    assertEquals(pair("east", "west", WHOLE), shared(before));
    assertEquals(pair("east", "west", WHOLE), shared(after));
  }

  @Test
  void aPartUnderARoleTheOwnsBlockDropsClaimsNothing() {
    var owns = Map.of("west", Set.of(SHELL.name().text()));
    var world = new World(BOUNDS, List.of(), owns, PlanData.registry());
    var clear = new Form.Clear(box(11, 1, 0, 11, 1, 0));

    var guard = new Form.GuardedSolid(pierCell(2), STONE, List.of("minecraft:air"));
    for (Form dropped :
        List.of(
            new Form.Solid(pierCell(2), STONE), guard, floorColumns(STONE), pierColumns(STONE))) {
      var forms = twoBridges(bridge(10), List.of(dropped, clear, CARRIES));
      assertEquals(List.of(), shared(world.plan(forms)));
    }
    var kept = List.<Form>of(new Form.Solid(pierCell(2), DIRT_SHELL), clear, CARRIES);
    assertEquals(pair("east", "west", WHOLE), shared(world.plan(twoBridges(bridge(10), kept))));
  }

  @Test
  void aPartOfAirClaimsNothing() {
    for (Form air :
        List.of(
            new Form.Solid(pierCell(1), part(BODY, "air")),
            new Form.Columns(pierCell(1), part(BODY, "air"), List.of()),
            new Form.GuardedSolid(pierCell(0), part(BODY, "air"), List.of("minecraft:stone")))) {
      assertEquals(List.of(), shared(twoBridges(bridge(10), List.of(air, CARRIES))));
    }
  }

  @Test
  void anElementThatNamesItselfClaimsNothing() {
    var deck = List.of(DECK_CELLS, DECK_SPAN, CARRIES);

    assertEquals(List.of(), shared(Map.of("deck", deck, "east", bridge(9))));
  }

  @Test
  void aFailedElementClaimsNothing() {
    var good = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());
    var bad = besidePier("test:unlisted", Map.of(), carriesTheDeck());
    var post = World.PLAIN.lower(Map.of("post", bridge(10))).get("post");
    good.put("post", post);
    bad.put("post", post);

    assertEquals(
        pair("pier", "post", WHOLE),
        shared(World.PLAIN.plan(good, Rules.NONE, Reports.NONE, Set.of())));
    assertEquals(List.of(), shared(World.PLAIN.plan(bad, Rules.NONE, Reports.NONE, Set.of())));
  }

  @Test
  void aDeckThatAFailedElementNamesStillHasItsStretchJudged() {
    var elements =
        List.of(
            element("deck", "deck"),
            element("east", "bridge"),
            element("post", "post", namingTheDeck()),
            element("west", "bridge"));
    var lowered =
        World.PLAIN.lower(
            elements,
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            kind("bridge", e -> bridge(e.name().text().equals("east") ? 9 : 10)),
            refusing("post"));

    var planned = World.PLAIN.plan(lowered, Rules.NONE, Reports.NONE, Set.of());

    assertEquals(pair("east", "west", WHOLE), shared(planned));
  }

  @Test
  void aClaimIsOfTheCellsTheDeckHasAlone() {
    // The cover's body takes x 3 and x 4 from the deck's envelope.
    var forms = new TreeMap<>(twoBridges(bridge(9), bridge(10)));
    forms.put("deck", List.of(new Form.Solid(box(2, 1, 0, 5, 1, 0), DIRT_SHELL), DECK_SPAN));
    forms.put("cover", List.of(new Form.Solid(box(3, 1, 0, 4, 1, 0), STONE)));

    assertEquals(pair("east", "west", "[2, 5]"), shared(forms));
  }

  @Test
  void aClaimHoldsTheCellsAGuardOfTheDeckLeaves() {
    Form guard = new Form.GuardedSolid(box(2, 1, 0, 5, 1, 0), DIRT, List.of("minecraft:air"));
    var forms = new TreeMap<>(twoBridges(bridge(9), bridge(10)));
    forms.put("deck", List.of(guard, DECK_SPAN));

    CellPlanner.Planned before = World.PLAIN.plan(forms);
    CellPlanner.Planned after = World.PLAIN.after(before).plan(forms);

    assertEquals(pair("east", "west", WHOLE), shared(before));
    assertEquals(pair("east", "west", WHOLE), shared(after));
  }

  @Test
  void anElementARuleRefusesClaimsNothingAfterItsClaimsWereJudged() {
    var lowered = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());
    lowered.put("post", World.PLAIN.lower(Map.of("post", bridge(10))).get("post"));

    var planned = World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of());

    assertEquals(List.of(Code.SETTING), codes(planned));
  }

  @Test
  void judgingAgainAfterARefusalLeavesOneFindingAtEachElementOfAPair() {
    // The rule refuses the pier, which carries nothing.
    var lowered = besidePier("minecraft:dirt", Map.of());
    World.PLAIN.lower(Map.of("east", bridge(10), "west", bridge(11))).forEach(lowered::put);

    var planned = World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of());

    assertEquals(
        List.of(Code.SETTING, Code.PHYSICAL_SHARED_STRETCH, Code.PHYSICAL_SHARED_STRETCH),
        codes(planned));
  }

  @Test
  void aDeckThatARuleRefusesHasNoStretchJudged() {
    var elements =
        List.of(element("deck", "deck"), element("east", "bridge"), element("west", "bridge"));
    var lowered =
        World.PLAIN.lower(
            elements,
            Map.of(),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
            kind("bridge", e -> bridge(e.name().text().equals("east") ? 9 : 10)));

    var planned = World.PLAIN.plan(lowered, refusingRule("deck"), Reports.NONE, Set.of());

    assertEquals(List.of(Code.SETTING), codes(planned));
  }

  @Test
  void judgingAgainAfterARefusalStillJudgesNoDeckHeldForAConflict() {
    var forms = new TreeMap<>(twoBridges(bridge(9), bridge(10)));
    forms.put("wall", List.of(new Form.Solid(box(5, 1, 0, 5, 1, 0), STONE)));
    var lowered = World.PLAIN.lower(forms);
    var pier = List.<Form>of(new Form.Solid(box(11, 1, 0, 11, 1, 0), STONE));
    lowered.putAll(
        World.PLAIN.lower(List.of(element("pier", "pier")), Map.of(), kind("pier", e -> pier)));

    var planned = World.PLAIN.plan(lowered, refusingRule(), Reports.NONE, Set.of());

    assertTrue(codes(planned).containsAll(List.of(Code.CONFLICT, Code.SETTING)));
    assertEquals(List.of(), shared(planned));
    assertEquals(List.of(), open(planned));
  }

  @Test
  void anElementWithAMalformedReportClaimsNothingOnceJudgedAgain() {
    var lowered = besidePier("minecraft:dirt", Map.of(), carriesTheDeck());
    lowered.put("post", World.PLAIN.lower(Map.of("post", bridge(10))).get("post"));
    ReportContributor broken = (element, planned) -> new Report.Str("\ud800");
    var reports =
        new Reports(
            List.of(
                new Reports.Registered(
                    COMPONENT, "pier", "look", broken, List.of(), List.of(), List.of())),
            ElementData.raw(Map.of()),
            UNSET_RADIUS);

    var planned = World.PLAIN.plan(lowered, Rules.NONE, reports, Set.of());

    assertEquals(List.of(Code.LOWERING), codes(planned));
  }

  @Test
  void aCellThatTwoBoxesOfACarrierHoldCountsOnce() {
    var twice = List.of(new Form.Solid(pierCell(0), STONE), CARRIES, CARRIES);

    assertEquals(pair("east", "west", WHOLE), shared(copiesInOneFile(World.PLAIN, twice)));
  }

  @Test
  void aGuardedSolidOrColumnsOfAirAfterAnotherPartLeaveTheClaim() {
    // Neither sets a cell once the stone and the air they ask about stand.
    Form kept = new Form.GuardedSolid(pierCell(0), STONE, List.of("minecraft:air"));
    Form cleared =
        new Form.GuardedSolid(pierCell(2), part(BODY, "air"), List.of("minecraft:stone"));
    assertEquals(
        pair("east", "west", WHOLE),
        shared(twoBridges(bridge(10), List.of(kept, cleared, CARRIES))));

    Form filled = new Form.Columns(box(11, 1, 0, 11, 3, 0), STONE, List.of());
    Form air = new Form.Columns(box(12, 1, 0, 12, 1, 0), part(BODY, "air"), List.of());
    var forms = twoBridges(bridge(10), List.of(filled, air, CARRIES));
    CellPlanner.Planned after = World.PLAIN.after(World.PLAIN.plan(forms)).plan(forms);

    assertEquals(pair("east", "west", WHOLE), shared(after));
    // The columns that built also still let their element carry.
    var alone =
        Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "west", List.of(filled, air, CARRIES));
    assertEquals(List.of(), beforeAndAfter(alone));
  }

  @Test
  void anElementHeldForAConflictClaimsByItsGuardedSolidAlone() {
    // The guard skips the stone of the floor, and the air beside it conflicts with the wall.
    Form guard = new Form.GuardedSolid(pierCell(0), STONE, List.of("minecraft:air"));
    Form air = new Form.Solid(pierCell(2), part(BODY, "air"));
    var forms = new TreeMap<>(twoBridges(bridge(10), List.of(guard, air, CARRIES)));
    forms.put("wall", List.of(new Form.Solid(pierCell(2), STONE)));

    var planned = World.PLAIN.plan(forms);

    assertTrue(codes(planned).contains(Code.CONFLICT));
    assertEquals(pair("east", "west", WHOLE), shared(planned));
  }

  @Test
  void aClaimHoldsTheCellsAGuardLeavesOutsideTheSpans() {
    // The deck's guard goes on from its span to x 9, where only the second bridge is clear of it.
    Form guard = new Form.GuardedSolid(box(2, 1, 0, 9, 1, 0), DIRT, List.of("minecraft:air"));
    var span = new Form.Span(box(2, 1, 0, 3, 1, 0), "the west end");
    var near = new Form.Carrier(new Name("deck"), box(2, 1, 0, 3, 1, 0));
    var far = new Form.Carrier(new Name("deck"), box(3, 1, 0, 9, 1, 0));
    Map<String, List<Form>> forms =
        Map.of(
            "deck", List.of(guard, span),
            "east", List.of(new Form.Solid(pierCell(3), STONE), near),
            "west", List.of(new Form.Solid(pierCell(2), STONE), far));

    CellPlanner.Planned before = World.PLAIN.plan(forms);
    CellPlanner.Planned after = World.PLAIN.after(before).plan(forms);

    // One cell of the two that the first bridge claims, which is half and no more.
    assertEquals(List.of(), shared(before));
    assertEquals(List.of(), shared(after));
  }

  @Test
  void aSolversLoweringGivesTheSameCellsWithSpansAndCarriers() {
    var lowering =
        new SolverLowering(
            PlanData.registry(), List.of(kind("deck", e -> List.of())), Map.of(), Map.of());
    var carrier = new Form.Carrier(new Name("pier"), box(9, 9, 9, 9, 9, 9));

    var plain = lowering.lower(COMPONENT, "deck", BOUNDS, List.of(DECK_CELLS));
    var spanned =
        lowering.lower(COMPONENT, "deck", BOUNDS, List.of(DECK_SPAN, DECK_CELLS, carrier, MISSED));

    assertEquals(plain, spanned);
    assertEquals(4, assertInstanceOf(FormLowering.Result.Laid.class, spanned).cells().size());
    assertEquals(
        Set.of("minecraft:dirt"), lowering.blocks(List.of(DECK_CELLS, DECK_SPAN, carrier)));
  }
}
