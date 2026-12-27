package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCells;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the extension rules the plan calls once the elements are composed. The conformance cases
/// show the same through a jar.
class ExtensionRulesTest {
  private static final String COMPONENT = "fixture.rules";
  private static final String DIRT = "minecraft:dirt";
  private static final String UNLISTED = "test:unlisted";

  private static final StoredSnapshot FLOOR = SupportedFloor.snapshot();

  private static Rules.Registered registered(
      String component, String kind, String name, int margin, Rule rule) {
    return new Rules.Registered(
        component, kind, name, margin, rule, List.of(), List.of(), List.of());
  }

  private static Rules.Registered registered(String kind, String name, int margin, Rule rule) {
    return registered(COMPONENT, kind, name, margin, rule);
  }

  private static Rules rules(Rules.Registered... registered) {
    return new Rules(List.of(registered), Map.of());
  }

  // The plan of the extension elements, under the rules.
  private static CellPlanner.Planned plan(Rules rules, Lowered... lowered) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            java.util.Arrays.stream(lowered).map(Lowered::element).toList(),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, List.of(lowered)),
        new CellPlanner.Stored(FLOOR, PlanData.registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(Conditions.NONE, rules, Reports.NONE));
  }

  private static Site.Extension extension(
      String name, String component, String kind, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 2, 7), component, kind, members, Map.of());
  }

  // An element of the kind of the component whose cells are the given ones, each of dirt, at y 1.
  private static Lowered.Composed element(String name, String kind, Position... cells) {
    return element(extension(name, COMPONENT, kind, Map.of()), DIRT, cells);
  }

  private static Lowered.Composed element(
      Site.Extension extension, String block, Position... cells) {
    var owner =
        new PlanCell.Owner(extension.name(), new PlanCell.Role("rules:body", "body", false));
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);

    for (Position cell : cells) {
      set.put(
          cell,
          new Lowered.SetCell(
              block, Map.of(), Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));
    }

    return PlanData.composed(extension, set, false);
  }

  private static List<String> messages(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .map(finding -> assertInstanceOf(Finding.Named.class, finding))
        .filter(named -> named.code() == Code.RULE_EXTENSION)
        .map(named -> named.cause().text() + " " + named.name())
        .toList();
  }

  @Test
  void aFinishedRuleReadsOnlyItsColumnsAndDoesNotChangeTheFaceMargin() {
    var starts = Set.of(new Position(0, 65, 0), new Position(2, 70, 0));
    var view = new ColumnView(at -> Optional.of(PlanData.STONE), starts, 64);
    for (var at :
        List.of(new Position(0, 65, 0), new Position(0, 129, 0), new Position(2, 134, 0))) {
      assertEquals("minecraft:stone", view.block((int) at.x(), (int) at.y(), (int) at.z()));
    }
    for (var at :
        List.of(
            new Position(1, 66, 0),
            new Position(0, 64, 0),
            new Position(0, 130, 0),
            new Position(2, 69, 0))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> view.block((int) at.x(), (int) at.y(), (int) at.z()));
    }
    var end =
        new ColumnView(
            at -> Optional.of(PlanData.AIR), Set.of(new Position(0, Integer.MAX_VALUE, 0)), 64);
    assertThrows(IllegalArgumentException.class, () -> end.block(0, Integer.MIN_VALUE, 0));
    var finished = finished(64, (element, world) -> List.of());
    assertEquals(OptionalInt.empty(), rules(finished).margin(Conditions.NONE));
    assertEquals(
        OptionalInt.of(3),
        rules(finished, registered("lane", "ordinary", 3, (element, world) -> List.of()))
            .margin(Conditions.NONE));
  }

  private static Rules.Registered finished(int height, Rule rule) {
    return new Rules.Registered(
        COMPONENT, "lane", "clear", height, rule, List.of(), List.of(), List.of(), true);
  }

  @Test
  void finishedRulesShareTheFinalPassAndPositionCap() {
    var calls = new ArrayList<String>();
    var positions = new ArrayList<Position>();
    for (int x = 16; x >= 0; x--) positions.add(new Position(x, 1, 5));
    positions.add(positions.getFirst());
    PositionedRule positioned =
        (element, view) -> {
          calls.add("finished");
          assertEquals("minecraft:stone", view.block(3, 0, 5));
          return List.of(new PositionedRule.Problem("occupied", positions));
        };
    Rule ordinary =
        (element, view) -> {
          calls.add("ordinary");
          return List.of("ordinary");
        };
    var result =
        plan(
            rules(registered("lane", "later", 1, ordinary), finished(64, positioned)),
            element(
                extension("built", COMPONENT, "lane", Map.of()),
                "minecraft:stone",
                new Position(3, 0, 5)),
            element("empty", "lane"),
            element(
                extension("held", COMPONENT, "lane", Map.of()), UNLISTED, new Position(2, 1, 5)));
    assertEquals(List.of("finished", "ordinary"), calls);
    assertEquals(List.of("failed fixture.rules/later: ordinary"), messages(result));
    var finding =
        result.findings().stream()
            .filter(f -> f.code() == Code.RULE_FINISHED)
            .findFirst()
            .orElseThrow();
    assertEquals(16, finding.cells().listed().size());
    assertEquals(1, finding.cells().omitted());
    assertEquals(new FindingCells.Cell(0, 1, 5), finding.cells().listed().getFirst());
  }

  @Test
  void missingContentBlocksEvenWhenTheRuleAcceptsTheFallback() {
    var check =
        finished(
            64,
            (element, world) -> {
              assertEquals(RuleView.AIR, world.block(1, 16, 1));
              assertEquals(RuleView.AIR, world.block(1, 16, 1));
              return List.of();
            });
    var result = plan(rules(check), element("a", "lane", new Position(1, 1, 1)));
    var finding = assertInstanceOf(Finding.Named.class, result.findings().getFirst());
    assertEquals(Code.RULE_FINISHED, finding.code());
    assertEquals("unknown_content", finding.cause().text());
    assertEquals(FindingCells.of(List.of(new FindingCells.Cell(1, 16, 1))), finding.cells());
    assertEquals(1, result.cells().size());
  }

  @Test
  void aRuleIsCalledOnceForEachElementOfItsKindInNameOrderAndTheElementsRulesInNameOrder() {
    // The rules are registered out of order, an element of another kind
    // and one of another component are not passed to them, and the calls are not parallel.
    var calls = new ArrayList<String>();
    Rule alpha = recording(calls, "alpha");
    Rule zeta = recording(calls, "zeta");
    Rule omega = recording(calls, "omega");

    CellPlanner.Planned planned =
        plan(
            rules(
                registered("lane", "zeta", 1, zeta),
                registered("lane", "alpha", 1, alpha),
                registered("strip", "omega", 1, omega)),
            element("b", "lane", new Position(1, 1, 5)),
            element("a", "lane", new Position(2, 1, 5)),
            element("s", "strip", new Position(3, 1, 5)),
            element(
                extension("o", "fixture.other", "lane", Map.of()), DIRT, new Position(4, 1, 5)));

    assertEquals(List.of("a/alpha", "a/zeta", "b/alpha", "b/zeta", "s/omega"), calls);
    assertEquals(List.of(), planned.findings());
  }

  private static Rule recording(List<String> calls, String name) {
    return (element, view) -> {
      calls.add(element.name().text() + "/" + name);

      return List.of();
    };
  }

  @Test
  void eachTextIsAFindingOfTheRuleCodePlacedAtTheElementNamingTheComponentAndTheRule() {
    // The message is the component, a slash, the rule, a colon and the
    // text, and the element keeps its cells.
    Rule rule = (element, view) -> List.of("one", "two words");

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "wide", 1, rule)),
            element("a", "lane", new Position(2, 1, 5)));

    assertEquals(
        List.of("failed fixture.rules/wide: one", "failed fixture.rules/wide: two words"),
        messages(planned));
    var first = assertInstanceOf(Finding.Named.class, planned.findings().getFirst());
    assertEquals(new Place.Position("a.ae", 2, 7), first.place());
    assertEquals("fixture.rules/wide: one", first.message());
    assertEquals(1, planned.cells().size());
  }

  @Test
  void findingsAreInTheOrderOfPlacesThenMessagesWhateverOrderTheRulesRanAndReturned() {
    // The elements run in name order, b after a, but the finding of b is at a path
    // that sorts first, and the texts of one rule come in the order of their messages.
    Rule rule = (element, view) -> List.of("zebra", "apple");
    var a = extension("a", COMPONENT, "lane", Map.of());
    var b =
        new Site.Extension(
            "b", new Place.Position("0.ae", 1, 1), COMPONENT, "lane", Map.of(), Map.of());

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "text", 1, rule)),
            element(a, DIRT, new Position(2, 1, 5)),
            element(b, DIRT, new Position(4, 1, 5)));

    assertEquals(
        List.of(
            "failed fixture.rules/text: apple",
            "failed fixture.rules/text: zebra",
            "failed fixture.rules/text: apple",
            "failed fixture.rules/text: zebra"),
        messages(planned));
    var places =
        planned.findings().stream().map(finding -> ((Place.Position) finding.place()).path());
    assertEquals(List.of("0.ae", "0.ae", "a.ae", "a.ae"), places.toList());
  }

  @Test
  void aRuleThatReturnsNothingChangesNothing() {
    // The plan is that of the same elements with no rule.
    var elements =
        new Lowered[] {
          element("a", "lane", new Position(2, 1, 5)), element("b", "lane", new Position(3, 1, 5))
        };

    CellPlanner.Planned without = plan(Rules.NONE, elements);
    CellPlanner.Planned with =
        plan(rules(registered("lane", "quiet", 1, (element, view) -> List.of())), elements);

    assertEquals(without, with);
  }

  @Test
  void anElementHeldOutOfThePlanIsNotPassedToARule() {
    // The first sets a block the registry dump does not list, so it is `AE5001`.
    var calls = new ArrayList<String>();
    Rule rule =
        (element, view) -> {
          calls.add(element.name().text());

          return List.of("seen");
        };

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "seen", 1, rule)),
            element(
                extension("held", COMPONENT, "lane", Map.of()), UNLISTED, new Position(2, 1, 5)),
            element("kept", "lane", new Position(4, 1, 5)));

    assertEquals(List.of("kept"), calls);
    assertEquals(List.of("failed fixture.rules/seen: seen"), messages(planned));
  }

  @Test
  void aRuleIsCalledForAnElementWhoseCellsAreInPlaceAndNotForOneThatSetsNoCell() {
    // `built` sets the stone the floor holds already, so it writes nothing and its rule still runs
    // on its cells. `data` sets no cell, which leaves a rule's view nothing to start from.
    var calls = new ArrayList<String>();
    Rule rule =
        (element, view) -> {
          calls.add(element.name().text());

          return List.of("seen");
        };

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "seen", 1, rule)),
            element(
                extension("built", COMPONENT, "lane", Map.of()),
                "minecraft:stone",
                new Position(3, 0, 5)),
            element("data", "lane"));

    assertEquals(List.of("built"), calls);
    assertEquals(List.of("failed fixture.rules/seen: seen"), messages(planned));
    assertEquals(List.of(), planned.cells());
    assertEquals(
        List.of(
            "AE4360 failed fixture.rules/seen: seen",
            "AE5007 nothing_written built",
            "AE5007 sets_no_cells data"),
        CellPlannerFixtures.described(planned));
  }

  @Test
  void theViewShowsTheWorldAfterThePlanWithinTheMarginInFaceSteps() {
    // The cell beside the element holds the dirt another element sets, the cell under
    // it the snapshot's stone, one above it air, and a cell off the snapshot's chunk reads as air.
    var seen = new ArrayList<String>();
    Rule rule =
        (element, view) -> {
          seen.add(view.block(3, 1, 5));
          seen.add(view.block(2, 0, 5));
          seen.add(view.block(2, 2, 5));
          seen.add(view.block(4, 1, 5));

          return List.of();
        };

    plan(
        rules(registered("lane", "look", 2, rule)),
        element("a", "lane", new Position(2, 1, 5)),
        element("b", "strip", new Position(3, 1, 5)));

    assertEquals(
        List.of(DIRT, "minecraft:stone", "minecraft:air", "minecraft:air"), seen.subList(0, 4));
  }

  @Test
  void aCellBeyondTheSnapshotReadsAsAirAndACellPastTheMarginThrows() {
    // x 17 is two steps from the element at x 15 and off the one chunk the snapshot
    // read, and a cell at the corner is three face steps away though one step in each axis.
    var air = new ArrayList<String>();
    Rule inside =
        (element, view) -> {
          air.add(view.block(17, 1, 5));

          return List.of();
        };
    Rule corner = (element, view) -> List.of(view.block(3, 2, 6));

    plan(
        rules(registered("lane", "edge", 2, inside)), element("a", "lane", new Position(15, 1, 5)));

    var thrown =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                plan(
                    rules(registered("lane", "corner", 2, corner)),
                    element("a", "lane", new Position(2, 1, 5))));

    assertEquals(List.of("minecraft:air"), air);
    assertEquals(
        "the cell [3, 2, 6] is past the margin of 2 from the cells of the element",
        thrown.getMessage());
  }

  @Test
  void aCellAtExactlyTheMarginIsReadableAndOneMoreStepIsNot() {
    // The margin counts face steps from any cell of the element, not from its first.
    Rule edge = (element, view) -> List.of(view.block(5, 1, 5), view.block(2, 1, 7));
    Rule past = (element, view) -> List.of(view.block(6, 1, 5));
    Lowered wide = element("a", "lane", new Position(2, 1, 5), new Position(3, 1, 5));

    assertEquals(
        List.of(
            "failed fixture.rules/edge: minecraft:air", "failed fixture.rules/edge: minecraft:air"),
        messages(plan(rules(registered("lane", "edge", 2, edge)), wide)));
    assertThrows(
        IllegalArgumentException.class,
        () -> plan(rules(registered("lane", "past", 2, past)), wide));
  }

  @Test
  void anExceptionFromARuleEndsThePlanUnchanged() {
    var thrown = new IllegalStateException("the rule failed");
    Rule rule =
        (element, view) -> {
          throw thrown;
        };

    var caught =
        assertThrows(
            IllegalStateException.class,
            () ->
                plan(
                    rules(registered("lane", "boom", 1, rule)),
                    element("a", "lane", new Position(2, 1, 5))));

    assertSame(thrown, caught);
  }

  @Test
  void aTextOf200CodePointsIsAcceptedWhateverItsLengthInChars() {
    // A supplementary character is one code point and two chars.
    String longest = "😀".repeat(200);
    Rule rule = (element, view) -> List.of(longest);

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "long", 1, rule)),
            element("a", "lane", new Position(2, 1, 5)));

    assertEquals(List.of("failed fixture.rules/long: " + longest), messages(planned));
  }

  @Test
  void aTextOfMoreThan200CodePointsOrWithALineBreakOrNothingEndsThePlan() {
    var element = element("a", "lane", new Position(2, 1, 5));
    var nulls = new ArrayList<String>();
    nulls.add(null);

    for (String text : List.of("x".repeat(201), "two\nlines", "two\rlines", "two\r\nlines")) {
      Rule rule = (given, view) -> List.of(text);

      assertThrows(
          IllegalArgumentException.class,
          () -> plan(rules(registered("lane", "bad", 1, rule)), element),
          text);
    }

    assertThrows(
        NullPointerException.class,
        () -> plan(rules(registered("lane", "null_text", 1, (given, view) -> nulls)), element));
    assertThrows(
        NullPointerException.class,
        () -> plan(rules(registered("lane", "null_list", 1, (given, view) -> null)), element));
  }

  // The finding of the rule at the element, as the plan gives it.
  private static List<Finding.Named> ruleFindings(CellPlanner.Planned planned) {
    return planned.findings().stream()
        .map(finding -> assertInstanceOf(Finding.Named.class, finding))
        .filter(named -> named.code() == Code.RULE_EXTENSION)
        .toList();
  }

  private static FindingCells cellsOf(long... xs) {
    var cells = new ArrayList<FindingCells.Cell>();
    for (long x : xs) {
      cells.add(new FindingCells.Cell(x, 1, 5));
    }

    return FindingCells.of(cells);
  }

  @Test
  void aPositionedRulesProblemsAreFindingsAboutTheirPositionsPutInOrderAndMadeDistinct() {
    // Positions far outside the margin of 1 are not a read, so they abort nothing.
    PositionedRule rule =
        (element, view) ->
            List.of(
                new PositionedRule.Problem(
                    "high",
                    List.of(new Position(9, 1, 5), new Position(2, 1, 5), new Position(9, 1, 5))),
                new PositionedRule.Problem("bare", List.of()));

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "wide", 1, rule)),
            element("a", "lane", new Position(2, 1, 5)));

    var found = ruleFindings(planned);
    assertEquals(
        List.of("fixture.rules/wide: bare", "fixture.rules/wide: high"),
        found.stream().map(Finding::message).toList());
    assertEquals(FindingCells.NONE, found.get(0).cells());
    assertEquals(cellsOf(2, 9), found.get(1).cells());
    assertEquals(new Place.Position("a.ae", 2, 7), found.get(1).place());
  }

  @Test
  void aProblemListsAtMost16CellsAndCountsTheRestAndOrdersEqualLinesByTheirCells() {
    // Two problems of one text whose first 16 cells are the same differ in the count left out, and
    // the one that leaves fewer out comes first.
    var many = new ArrayList<Position>();
    for (int x = 0; x < 18; x++) {
      many.add(new Position(x, 1, 5));
    }
    PositionedRule rule =
        (element, view) ->
            List.of(
                new PositionedRule.Problem("crowd", many),
                new PositionedRule.Problem("crowd", many.subList(0, 17)));

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "crowd", 1, rule)),
            element("a", "lane", new Position(2, 1, 5)));

    var found = ruleFindings(planned);
    assertEquals(2, found.size());
    assertEquals(16, found.get(0).cells().listed().size());
    assertEquals(1, found.get(0).cells().omitted());
    assertEquals(2, found.get(1).cells().omitted());
  }

  @Test
  void aRuleThatIsNotAPositionedRuleGivesFindingsWithNoCell() {
    Rule rule = (element, view) -> List.of("plain");

    CellPlanner.Planned planned =
        plan(
            rules(registered("lane", "plain", 1, rule)),
            element("a", "lane", new Position(2, 1, 5)));

    assertEquals(FindingCells.NONE, ruleFindings(planned).getFirst().cells());
  }

  @Test
  void aPositionedRulesProblemIsHeldToTheBoundsOfARulesTextAndNullEndsThePlan() {
    var element = element("a", "lane", new Position(2, 1, 5));
    var nulls = new ArrayList<PositionedRule.Problem>();
    nulls.add(null);

    for (String text : List.of("x".repeat(201), "two\nlines", "two\rlines")) {
      PositionedRule rule =
          (given, view) ->
              List.of(new PositionedRule.Problem(text, List.of(new Position(2, 1, 5))));

      assertThrows(
          IllegalArgumentException.class,
          () -> plan(rules(registered("lane", "bad", 1, rule)), element),
          text);
    }

    assertThrows(
        NullPointerException.class,
        () ->
            plan(
                rules(registered("lane", "null_problem", 1, (PositionedRule) (g, v) -> nulls)),
                element));
    assertThrows(
        NullPointerException.class,
        () ->
            plan(
                rules(registered("lane", "null_list", 1, (PositionedRule) (g, v) -> null)),
                element));
  }

  @Test
  void aRuleReadsTheMembersAndDataFilesOfItsElementAndNoFeatureOrFacet() {
    // The element is read as a lowerer's is, with no read declared.
    var box = new Box(new Position(2, 1, 5), new Position(3, 1, 6));

    var members =
        Map.<String, Site.MemberValue>of(
            "at",
            new Site.MemberValue.BoxValue(box),
            "tablet",
            new Site.MemberValue.DataFileValue("data/tablet.txt"));

    var declared =
        List.of(
            new Member(new Name("at"), Member.Type.BOX),
            new Member(new Name("tablet"), Member.Type.DATA_FILE));

    var at = new Name("at");
    var body = new RoleName("rules:body");

    var seen = new ArrayList<String>();

    Rule rule =
        (element, view) -> {
          seen.add(element.name().text() + " " + element.box(at).max().z());
          ByteBuffer bytes = element.dataFile(new Name("tablet"));
          seen.add(StandardCharsets.UTF_8.decode(bytes).toString());

          assertThrows(
              IllegalArgumentException.class, () -> element.feature(at, new Name("height")));
          assertThrows(IllegalArgumentException.class, () -> element.facet(at, body));
          assertThrows(IllegalArgumentException.class, () -> element.composedFacet(at, body));

          return List.of();
        };
    var kind =
        new Rules.Registered(COMPONENT, "lane", "look", 1, rule, declared, List.of(), List.of());
    var tablet = "stone\n".getBytes(StandardCharsets.UTF_8);

    plan(
        new Rules(List.of(kind), Map.of("data/tablet.txt", tablet)),
        element(extension("a", COMPONENT, "lane", members), DIRT, new Position(2, 1, 5)));

    assertEquals(List.of("a 6", "stone\n"), seen);
    // The rule reads the plan's copy of the bytes through a read-only buffer.
    assertArrayEquals("stone\n".getBytes(StandardCharsets.UTF_8), tablet);
  }

  @Test
  void theManifestMarginIsTheLargestOfTheRulesAndTheConditions() {
    // A condition's margin is 1.
    Rule rule = (element, view) -> List.of();
    var seam =
        new Conditions(
            List.of(new Conditions.Seam(COMPONENT, "lane", sorted(), sorted())), List.of());
    var one = rules(registered("lane", "a", 1, rule));
    var three = rules(registered("lane", "a", 1, rule), registered("lane", "b", 3, rule));

    assertEquals(OptionalInt.empty(), PlanData.margin(Rules.NONE, Conditions.NONE));
    assertEquals(OptionalInt.of(1), PlanData.margin(Rules.NONE, seam));
    assertEquals(OptionalInt.of(1), PlanData.margin(one, Conditions.NONE));
    assertEquals(OptionalInt.of(3), PlanData.margin(three, Conditions.NONE));
    assertEquals(OptionalInt.of(3), PlanData.margin(three, seam));
    assertEquals(OptionalInt.of(1), PlanData.margin(one, seam));
  }

  private static SortedSet<String> sorted(String... names) {
    return new TreeSet<>(List.of(names));
  }
}
