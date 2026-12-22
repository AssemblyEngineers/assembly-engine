package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the clauses of spans and carriers that the fixtures' model cannot state: a cell of a span
/// that another element takes, the members through which a failed element names another, each code
/// that fails an element, a carrier that is held out of the plan, the cap of a finding's cells and
/// the cells `span_outside` is judged on.
class CarriedSpansPlanTest {
  private static final String COMPONENT = "fixture.spans";
  private static final Role BODY =
      new Role(new RoleName("spans:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role SHELL =
      new Role(new RoleName("spans:shell"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final Part STONE = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Part DIRT = Part.of(BODY, "a", new BlockState("minecraft:dirt", Map.of()));
  private static final Part DIRT_SHELL =
      Part.of(SHELL, "a", new BlockState("minecraft:dirt", Map.of()));
  private static final Name RADIUS = new Name("min_radius");
  private static final SettingsDeclaration GROUP =
      new SettingsDeclaration(
          new Name("transport"), List.of(Member.required(RADIUS, Member.Type.INTEGER)));

  /// One chunk, 16 layers from y 0.
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 15, 15));

  /// A snapshot whose chunk is stone in layer 0 and air above.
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

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(new Position(x0, y0, z0), new Position(x1, y1, z1));
  }

  private static Site.Extension element(
      String name, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, members, Map.of());
  }

  private static Registration kind(String name, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(SHELL.name().text(), SHELL);

    return new Registration(
        name, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  private static Map<String, Lowered> lower(
      List<Site.Extension> elements, Map<String, Cause> failures, Registration... kinds) {
    var site =
        new Site(
            "minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of(), Map.of());
    var inputs =
        new Lowering.Inputs(site, SNAPSHOT, PlanData.registry(), Map.of(), Map.of(), Map.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element : Lowering.lower(List.of(kinds), inputs, failures)) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  // What the elements of the kind `deck` lower to, each with the forms of its entry.
  private static Map<String, Lowered> lower(Map<String, List<Form>> forms) {
    var elements = new ArrayList<Site.Extension>();
    forms.keySet().stream().sorted().forEach(name -> elements.add(element(name, "deck", Map.of())));

    return lower(elements, Map.of(), kind("deck", e -> forms.get(e.name().text())));
  }

  private static CellPlanner.Planned plan(Rules rules, Iterable<Lowered> lowered) {
    var all = new TreeMap<String, Lowered>();
    lowered.forEach(element -> all.put(element.element().name(), element));
    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            all.values().stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, List.copyOf(all.values())),
        new CellPlanner.Stored(SNAPSHOT, PlanData.registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(Conditions.NONE, rules, Reports.NONE));
  }

  private static List<Finding> uncarried(Rules rules, Map<String, Lowered> lowered) {
    return plan(rules, lowered.values()).findings().stream()
        .filter(finding -> finding.code() == Code.PHYSICAL_UNCARRIED_SPAN)
        .toList();
  }

  // Each finding of an uncarried span as the element, the label, and the x of each listed cell.
  private static List<String> open(List<Finding> findings) {
    var open = new ArrayList<String>();
    for (Finding finding : findings) {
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

  private static List<String> open(Map<String, List<Form>> forms) {
    return open(uncarried(Rules.NONE, lower(forms)));
  }

  private static Set<Cause> causes(Form... forms) {
    Lowered deck = lower(Map.of("deck", List.of(forms))).get("deck");

    return assertInstanceOf(Lowered.Unresolved.class, deck).causes();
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

  // The findings where a second element, whose members are those given, is refused.
  private static List<String> besideARefused(Map<String, Site.MemberValue> members) {
    Lowerer refuses =
        element -> {
          throw new LoweringRefusal("no");
        };

    return open(
        uncarried(
            Rules.NONE,
            lower(
                List.of(element("deck", "deck", Map.of()), element("pier", "pier", members)),
                Map.of(),
                kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)),
                kind("pier", refuses))));
  }

  @Test
  void aFailedElementNamesTheDeckThroughAListAndThroughARecord() {
    List<String> finding = List.of("deck the middle [2, 3, 4, 5]");

    assertEquals(finding, besideARefused(Map.of()));
    assertEquals(
        List.of(), besideARefused(Map.of("over", new Site.MemberValue.ElementValue("deck"))));
    assertEquals(
        List.of(),
        besideARefused(Map.of("over", new Site.MemberValue.ElementsValue(List.of("deck")))));
    assertEquals(
        List.of(),
        besideARefused(
            Map.of(
                "rows",
                new Site.MemberValue.RecordsValue(
                    List.of(Map.of("over", new Site.MemberValue.ElementValue("deck")))))));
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
  void anElementWhoseSolvedDataIsStaleFailsAndSoNamesTheDeck() {
    var over = Map.<String, Site.MemberValue>of("over", new Site.MemberValue.ElementValue("deck"));
    var lowered =
        lower(
            List.of(element("deck", "deck", Map.of()), element("pier", "deck", over)),
            Map.of("pier", Cause.STALE),
            kind("deck", e -> List.of(DECK_CELLS, DECK_SPAN)));

    assertInstanceOf(Lowered.Unresolved.class, lowered.get("pier"));
    assertEquals(List.of(), open(uncarried(Rules.NONE, lowered)));
  }

  // The deck beside a `pier` whose one cell is of the block, which carries the whole deck and whose
  // members are those given.
  private static Map<String, Lowered> besideACarrier(
      String block, Map<String, Site.MemberValue> members) {
    var lowered = lower(Map.of("deck", List.of(DECK_CELLS, DECK_SPAN)));
    var owner = new PlanCell.Owner("pier", new PlanCell.Role("spans:body", "body", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        new Position(9, 1, 0),
        new Lowered.SetCell(
            block,
            Map.of(),
            java.util.Optional.of(owner),
            Lowered.Standing.STRUCTURE,
            java.util.Optional.empty()));
    var carrier = new Form.Carrier(new Name("deck"), box(2, 1, 0, 5, 1, 0));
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
            Lowered.Carrying.of(List.of(carrier))));

    return lowered;
  }

  @Test
  void anElementWhoseCellsCannotBePlannedFails() {
    var over = Map.<String, Site.MemberValue>of("over", new Site.MemberValue.ElementValue("deck"));
    List<String> finding = List.of("deck the middle [2, 3, 4, 5]");

    assertEquals(
        List.of(), open(uncarried(Rules.NONE, besideACarrier("minecraft:dirt", Map.of()))));
    // A block the registry does not list is `AE5001`: the carrier no longer counts, and a member
    // that names the deck silences its finding.
    assertEquals(finding, open(uncarried(Rules.NONE, besideACarrier("test:unlisted", Map.of()))));
    assertEquals(List.of(), open(uncarried(Rules.NONE, besideACarrier("test:unlisted", over))));
  }

  @Test
  void anElementARuleRefusesForASettingFailsAfterItsCarriersWereCounted() {
    Rule reads =
        (element, view) -> {
          element.setting(RADIUS).integer();
          return List.of();
        };
    var rules =
        new Rules(
            List.of(
                new Rules.Registered(
                    COMPONENT, "pier", "reads", 1, reads, List.of(), List.of(), List.of())),
            ElementData.raw(Map.of()),
            new GroupSettings(Map.of(COMPONENT, GROUP), Map.of()));
    var over = Map.<String, Site.MemberValue>of("over", new Site.MemberValue.ElementValue("deck"));

    var alone = plan(rules, besideACarrier("minecraft:dirt", Map.of()).values());
    assertEquals(
        List.of(Code.SETTING, Code.PHYSICAL_UNCARRIED_SPAN),
        alone.findings().stream().map(Finding::code).sorted().toList());
    assertEquals(
        List.of("deck the middle [2, 3, 4, 5]"),
        open(uncarried(rules, besideACarrier("minecraft:dirt", Map.of()))));
    assertEquals(List.of(), open(uncarried(rules, besideACarrier("minecraft:dirt", over))));
  }

  @Test
  void aCarrierHeldOutOfThePlanDoesNotCountAndSilencesNothing() {
    // The pier and the post are both bodies at x 9, of two blocks, so both are held out.
    var carrier = new Form.Carrier(new Name("deck"), box(2, 1, 0, 5, 1, 0));
    var pier = List.<Form>of(new Form.Solid(box(9, 1, 0, 9, 1, 0), STONE), carrier);
    var post = List.<Form>of(new Form.Solid(box(9, 1, 0, 9, 1, 0), DIRT));
    var forms = Map.of("deck", List.of(DECK_CELLS, DECK_SPAN), "pier", pier, "post", post);

    assertEquals(List.of("deck the middle [2, 3, 4, 5]"), open(forms));
  }

  @Test
  void aFindingListsTheLowestCellsUpToTheCapAndCountsTheRest() {
    var cells = box(0, 1, 0, 15, 1, 2);
    var deck =
        List.<Form>of(
            new Form.Solid(cells, DIRT),
            new Form.Span(cells, "b"),
            new Form.Span(box(0, 1, 0, 0, 1, 0), "a"));

    var findings = uncarried(Rules.NONE, lower(Map.of("deck", deck)));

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
    var missed = new Form.Span(box(9, 1, 9, 9, 1, 9), "x");
    var terminal =
        new Form.Terminal(
            new Position(12, 1, 12), org.assemblyengine.extension.api.space.Side.EAST);

    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(DECK_CELLS, missed));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(DECK_CELLS, missed, terminal));
    // A part whose role is another component's is refused first, and the span is not judged.
    var foreign = new Role(new RoleName("other:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var wrong =
        new Form.Solid(
            box(2, 2, 0, 2, 2, 0),
            Part.of(foreign, "a", new BlockState("minecraft:dirt", Map.of())));
    assertEquals(Set.of(Cause.FOREIGN_ROLE), causes(DECK_CELLS, wrong, missed));
  }

  @Test
  void aSolversLoweringGivesNoCellForASpanOrACarrier() {
    var lowering =
        new SolverLowering(
            PlanData.registry(), List.of(kind("deck", e -> List.of())), Map.of(), Map.of());
    var carrier = new Form.Carrier(new Name("pier"), box(9, 9, 9, 9, 9, 9));

    var plain = lowering.lower(COMPONENT, "deck", BOUNDS, List.of(DECK_CELLS));
    var spanned =
        lowering.lower(COMPONENT, "deck", BOUNDS, List.of(DECK_SPAN, DECK_CELLS, carrier));
    var missed =
        lowering.lower(
            COMPONENT,
            "deck",
            BOUNDS,
            List.of(DECK_CELLS, new Form.Span(box(9, 1, 9, 9, 1, 9), "x")));

    assertEquals(plain, spanned);
    assertEquals(4, assertInstanceOf(FormLowering.Result.Laid.class, spanned).cells().size());
    assertEquals(new FormLowering.Result.Refused(List.of(Cause.SPAN_OUTSIDE)), missed);
    assertEquals(
        Set.of("minecraft:dirt"), lowering.blocks(List.of(DECK_CELLS, DECK_SPAN, carrier)));
  }

  @Test
  void aSpanOverCellsOutsideTheSiteIsNotOutsideItsElement() {
    // The solid reaches from x 14 to x 17, two cells past the bounds, and the span lies on those.
    var solid = new Form.Solid(box(14, 1, 0, 17, 1, 0), DIRT);
    var past = new Form.Span(box(16, 1, 0, 17, 1, 0), "x");
    var missed = new Form.Span(box(16, 3, 0, 17, 3, 0), "x");

    Lowered deck = lower(Map.of("deck", List.of(solid, past))).get("deck");

    assertEquals(true, assertInstanceOf(Lowered.Composed.class, deck).outside());
    assertEquals(Set.of(Cause.SPAN_OUTSIDE), causes(solid, missed));
  }

  @Test
  void aSpanIsNotJudgedWhileAGuardCannotReadACellOfItsBox() {
    // No chunk beyond x 15 is known, so the guarded solid's cells are not all known.
    var guarded = new Form.GuardedSolid(box(14, 0, 0, 17, 0, 0), DIRT, List.of("minecraft:stone"));
    var missed = new Form.Span(box(9, 3, 9, 9, 3, 9), "x");

    Lowered deck = lower(Map.of("deck", List.of(DECK_CELLS, guarded, missed))).get("deck");

    assertInstanceOf(Lowered.Composed.class, deck);
  }
}
