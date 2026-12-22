package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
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
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the clauses of spans and carriers that the fixtures' model cannot state: which cells are
/// asked where elements share them, which carriers count, the elements a failure silences and when
/// `span_outside` is judged.
class CarriedSpansPlanTest {
  private static final String COMPONENT = "fixture.spans";
  private static final Role BODY = role("body", SpatialClass.BODY);
  private static final Role SHELL = role("shell", SpatialClass.ENVELOPE);
  private static final Role SURFACE = role("surface", SpatialClass.SURFACE);
  private static final Role OVERLAY = role("overlay", SpatialClass.OVERLAY);
  private static final Part STONE = part(BODY, "stone");
  private static final Part DIRT = part(BODY, "dirt");
  private static final Part DIRT_SHELL = part(SHELL, "dirt");
  private static final Name RADIUS = new Name("min_radius");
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
      Box bounds, List<Site.Element> slabs, Map<String, Set<String>> owns, Registry registry) {
    static final World PLAIN = new World(BOUNDS, List.of(), Map.of(), PlanData.registry());

    private Site site(List<Site.Extension> elements) {
      return new Site("minecraft:overworld", bounds, slabs, elements, List.of(), List.of(), owns);
    }

    Map<String, Lowered> lower(
        List<Site.Extension> elements, Map<String, Cause> failures, Registration... kinds) {
      var inputs =
          new Lowering.Inputs(site(elements), SNAPSHOT, registry, Map.of(), Map.of(), Map.of());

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
          new CellPlanner.Stored(SNAPSHOT, registry),
          FamilyDeclarations.NONE,
          new CellPlanner.Declared(Conditions.NONE, rules, reports));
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
    for (Role role : List.of(BODY, SHELL, SURFACE, OVERLAY)) {
      roles.put(role.name().text(), role);
    }

    return new Registration(
        name, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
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
  // whose carriers are those given.
  private static Map<String, Lowered> besidePier(
      String block, Map<String, Site.MemberValue> members, Form.Carrier... carriers) {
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
            Lowered.Carrying.of(List.of(carriers))));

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
    Rule reads =
        (element, view) -> {
          element.setting(RADIUS).integer();
          return List.of();
        };

    return new Rules(
        List.of(
            new Rules.Registered(
                COMPONENT, "pier", "reads", 1, reads, List.of(), List.of(), List.of())),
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
  void aCarrierHeldOutOfThePlanDoesNotCountAndSilencesNothing() {
    // The pier and the post are both bodies at x 9, of two blocks, so both are held out.
    var pier = List.<Form>of(new Form.Solid(pierCell(1), STONE), CARRIES);
    var post = List.<Form>of(new Form.Solid(pierCell(1), DIRT));
    var forms = Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", pier, "post", post);

    assertEquals(OPEN, open(forms));
  }

  @Test
  void anElementHeldForAConflictHasNoSpanOfItsOwnJudged() {
    // The deck and the wall are bodies of two blocks at x 5.
    var deck = List.of(DECK_CELLS, DECK_SPAN);
    var wall = List.<Form>of(new Form.Solid(box(5, 1, 0, 5, 1, 0), STONE));

    var planned =
        World.PLAIN.plan(
            World.PLAIN.lower(Map.of("deck", deck, "wall", wall)),
            Rules.NONE,
            Reports.NONE,
            Set.of());

    assertTrue(codes(planned).contains(Code.CONFLICT));
    assertEquals(List.of(), open(planned));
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
  void spanOutsideComesAfterEveryOtherCause() {
    var terminal = new Form.Terminal(new Position(12, 1, 12), Side.EAST);

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(DECK_CELLS, MISSED));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(DECK_CELLS, MISSED, terminal));
    // A part whose role is another component's is refused first, and the span is not judged.
    var foreign = new Role(new RoleName("other:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var wrong = new Form.Solid(box(2, 2, 0, 2, 2, 0), part(foreign, "dirt"));
    assertEquals(Set.of(Cause.FOREIGN_ROLE), causes(DECK_CELLS, wrong, MISSED));
  }

  @Test
  void unseenGroundComesBeforeSpanOutside() {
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

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(deck(World.PLAIN, post, MISSED)));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(deck(under, post)));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(deck(under, post, MISSED)));
  }

  @Test
  void anElementThatDependsOnOneRefusedForASpanGetsDependency() {
    Form mark = new Form.Mark(new Name("end"), new Anchor.At(new Position(6, 1, 0)));
    var on = new Anchor.Named(new Name("deck"), new Name("end"));
    Form next = new Form.Stamp(on, 0, Map.of(new Position(0, 0, 0), DIRT));

    var lowered =
        World.PLAIN.lower(Map.of("deck", List.of(DECK_CELLS, mark, MISSED), "next", List.of(next)));

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(lowered.get("deck")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("next")));
  }

  @Test
  void anElementThatSetsACellOutsideTheSiteIsNotJudged() {
    // The solid reaches from x 14 to x 17, two cells past the bounds.
    var solid = new Form.Solid(box(14, 1, 0, 17, 1, 0), DIRT);

    Lowered deck = deck(World.PLAIN, solid, MISSED);

    assertTrue(assertInstanceOf(Lowered.Composed.class, deck).outside());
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

    assertInstanceOf(Lowered.Composed.class, deck(bodiesOnly(), DECK_CELLS, dropped, over));
    assertEquals(
        Set.of(Cause.SPAN_OUTSIDE), causes(deck(bodiesOnly(), DECK_CELLS, dropped, beside)));
  }

  // A sweep of envelope from x 10 to x 30, past the bounds.
  private static Form leaving() {
    var path =
        List.<Anchor>of(
            new Anchor.At(new Position(10, 1, 5)), new Anchor.At(new Position(30, 1, 5)));

    return new Form.Sweep(path, List.of(Section.run(0, 0, 0, DIRT_SHELL)));
  }

  @Test
  void aSpanIsNotJudgedWhereADroppedSweepLeavesTheSite() {
    var on = new Form.Span(box(12, 1, 5, 13, 1, 5), "x");

    assertInstanceOf(Lowered.Composed.class, deck(bodiesOnly(), DECK_CELLS, leaving(), on));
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
          assertInstanceOf(Lowered.Composed.class, deck(World.PLAIN, DECK_CELLS, holding));
          assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(DECK_CELLS, missing));
          assertInstanceOf(Lowered.Composed.class, deck(bodiesOnly(), leaving(), missing));
          assertInstanceOf(Lowered.Composed.class, deck(World.PLAIN, leaving(), missing));
        });
  }

  @Test
  void aCellThatAGuardCoversHoldsASpanWhateverStandsThere() {
    // The guard fills air alone and finds stone, so it sets no cell.
    Form guard = new Form.GuardedSolid(box(2, 0, 0, 5, 0, 0), DIRT, List.of("minecraft:air"));
    var under = new Form.Span(box(2, 0, 0, 5, 0, 0), "x");

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(DECK_CELLS, under));
    assertInstanceOf(Lowered.Composed.class, deck(World.PLAIN, DECK_CELLS, guard, under));
  }

  @Test
  void aSpanIsNotJudgedWhileAGuardCannotReadACell() {
    // The guard is inside the bounds, on a chunk the snapshot does not hold.
    var world = new World(box(0, 0, 0, 31, 15, 15), List.of(), Map.of(), PlanData.registry());
    Form guard = new Form.GuardedSolid(box(16, 1, 0, 17, 1, 0), DIRT, List.of("minecraft:air"));

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(deck(world, DECK_CELLS, MISSED)));
    assertInstanceOf(Lowered.Composed.class, deck(world, DECK_CELLS, guard, MISSED));
  }

  @Test
  void aSolversLoweringJudgesNoSpan() {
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
