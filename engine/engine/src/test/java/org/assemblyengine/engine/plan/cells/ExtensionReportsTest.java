package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the report contributors the plan calls once the elements are composed. The conformance
/// cases show the same through a jar.
class ExtensionReportsTest {
  private static final String COMPONENT = "fixture.reports";
  private static final String DIRT = "minecraft:dirt";

  private static final StoredSnapshot FLOOR = SupportedFloor.snapshot();

  private static Reports.Registered registered(
      String component, String kind, String name, ReportContributor contributor) {
    return new Reports.Registered(
        component, kind, name, contributor, List.of(), List.of(), List.of());
  }

  private static Reports.Registered registered(
      String kind, String name, ReportContributor contributor) {
    return registered(COMPONENT, kind, name, contributor);
  }

  private static CellPlanner.Planned plan(Reports reports, Lowered... lowered) {
    return plan(reports, Rules.NONE, PlanData.registry(), Map.of(), lowered);
  }

  private static CellPlanner.Planned plan(
      Reports reports,
      Rules rules,
      Registry registry,
      Map<String, List<String>> merges,
      Lowered... lowered) {
    return plan(reports, rules, new CellPlanner.Stored(FLOOR, registry), merges, lowered);
  }

  private static CellPlanner.Planned plan(
      Reports reports,
      Rules rules,
      CellPlanner.Stored stored,
      Map<String, List<String>> merges,
      Lowered... lowered) {
    return CellPlanner.plan(
        siteInput(List.of(lowered)),
        stored,
        new FamilyDeclarations(Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), merges, Map.of()),
        new CellPlanner.Declared(Conditions.NONE, rules, reports));
  }

  /// The site has only the extension elements supplied by each test, with no claims held yet.
  private static CellPlanner.SiteInput siteInput(List<Lowered> lowered) {
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            lowered.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());
    return new CellPlanner.SiteInput(site, lowered);
  }

  // The registry of `PlanData.supported()` with a block of two boolean properties a family may
  // merge and a colour it may not.
  private static final String LAMP = "test:lamp";

  private static Registry withLamp() {
    var blocks = new LinkedHashMap<>(PlanData.supported().blocks());
    var states =
        new Registry.States(
            Map.of(
                "east", List.of("true", "false"),
                "north", List.of("true", "false"),
                "tint", List.of("red", "blue")),
            Map.of("east", "false", "north", "false", "tint", "red"));
    blocks.put(LAMP, new Registry.Family("test", states, RegistryFixtures.plain()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  // An overlay of the lamp in the state given, owned by the element under an overlay role.
  private static Lowered.Composed lamp(String name, Position at, Map<String, String> state) {
    var owner = new PlanCell.Owner(name, new PlanCell.Role("reports:overlay", "overlay", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        at,
        new Lowered.SetCell(
            LAMP, state, Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));

    return PlanData.composed(extension(name, COMPONENT, "shelf"), cells, false);
  }

  private static CellPlanner.Planned plan(Reports.Registered contributor, Lowered... lowered) {
    return plan(new Reports(List.of(contributor), Map.of()), lowered);
  }

  private static Site.Extension extension(String name, String component, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 2, 7), component, kind, Map.of(), Map.of());
  }

  // An element of the kind whose cells are the given ones, each of dirt, at y 1.
  private static Lowered.Composed element(String name, String kind, Position... cells) {
    return element(extension(name, COMPONENT, kind), cells);
  }

  private static Lowered.Composed element(Site.Extension extension, Position... cells) {
    return element(extension, DIRT, cells);
  }

  private static Lowered.Composed element(
      Site.Extension extension, String block, Position... cells) {
    return element(extension, block, new PlanCell.Role("reports:body", "body", false), cells);
  }

  private static Lowered.Composed element(
      Site.Extension extension, String block, PlanCell.Role role, Position... cells) {
    var owner = new PlanCell.Owner(extension.name(), role);
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);

    for (Position cell : cells) {
      set.put(
          cell,
          new Lowered.SetCell(
              block, Map.of(), Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));
    }

    return PlanData.composed(extension, set, false);
  }

  // The element with one more set cell, at [3, 0, 5], that the snapshot holds already.
  private static Lowered.Composed withStoneInPlace(Lowered.Composed element) {
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.putAll(element.cells());
    var owner =
        new PlanCell.Owner(
            element.element().name(), new PlanCell.Role("reports:body", "body", false));
    cells.put(
        new Position(3, 0, 5),
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.of(owner),
            Lowered.Standing.STRUCTURE,
            Optional.empty()));

    return PlanData.composed(element.element(), cells, false);
  }

  private static String text(CellPlanner.Planned planned, String path) {
    return new String(planned.reports().get(path), StandardCharsets.UTF_8);
  }

  private static Report number(long value) {
    return new Report.Int(value);
  }

  private static Report nested(int depth) {
    Report report = Report.Bool.TRUE;

    for (int i = 0; i < depth; i++) {
      report = new Report.Arr(List.of(report));
    }

    return report;
  }

  @Test
  void reportEvaluationReusesPlacedWritesWhenOwnershipHasNoClaims() {
    // Element order differs from bottom-up order, so attribution must still locate the writer.
    var first =
        place(
            element("alpha", "shelf", new Position(2, 1, 5)),
            element("beta", "shelf", new Position(1, 1, 5)));
    var calls = new ArrayList<String>();
    var reports =
        new Reports(List.of(registered("shelf", "summary", recording(calls, "summary"))), Map.of());

    var unclaimed = first.withClaims(Set.of());
    var evaluated = unclaimed.evaluate(Rules.NONE, reports);

    assertSame(first, unclaimed);
    var write = evaluated.planned().cells().getFirst();
    assertSame(first.preliminary().cells().getFirst(), write);
    assertEquals("beta", evaluated.writerOf().apply(write).name());
    assertEquals(List.of("alpha/summary", "beta/summary"), calls);
    assertEquals(
        "{\"alpha\":true,\"beta\":true}",
        text(evaluated.planned(), "reports/reports.summary.json"));
  }

  @Test
  void reportEvaluationUsesThePlacementWithClaimedElementsHeld() {
    var claimed = new Position(1, 1, 5);
    var latch =
        element(
            extension("latch", COMPONENT, "shelf"),
            DIRT,
            new PlanCell.Role("reports:latch", "body", true),
            claimed);
    var free = new Position(2, 1, 5);
    var first = place(latch, element("free", "shelf", free));
    var calls = new ArrayList<String>();
    var reports =
        new Reports(List.of(registered("shelf", "summary", recording(calls, "summary"))), Map.of());

    var evaluated = first.withClaims(Set.of(claimed)).evaluate(Rules.NONE, reports).planned();

    assertEquals(
        List.of(claimed, free),
        first.preliminary().cells().stream().map(cell -> cell.at()).toList());
    assertEquals(free, evaluated.cells().getFirst().at());
    assertEquals(1, evaluated.cells().size());
    assertEquals(
        List.of(Cause.CLAIMED), evaluated.findings().stream().map(Finding::cause).toList());
    assertEquals(List.of("free/summary"), calls);
    assertEquals("{\"free\":true}", text(evaluated, "reports/reports.summary.json"));
  }

  private static CellPlanner.Placement place(Lowered... lowered) {
    return CellPlanner.place(
        siteInput(List.of(lowered)),
        new CellPlanner.Stored(FLOOR, PlanData.registry()),
        FamilyDeclarations.NONE,
        Conditions.NONE);
  }

  @Test
  void aContributorIsCalledOnceForEachElementOfItsKindInNameOrderAndTheElementsInNameOrder() {
    // The contributors are registered out of order, an element of another
    // kind and one of another component are not passed to them, and the calls are not parallel.
    var calls = new ArrayList<String>();
    ReportContributor alpha = recording(calls, "alpha");
    ReportContributor zeta = recording(calls, "zeta");
    ReportContributor omega = recording(calls, "omega");

    CellPlanner.Planned planned =
        plan(
            new Reports(
                List.of(
                    registered("shelf", "zeta", zeta),
                    registered("shelf", "alpha", alpha),
                    registered("crate", "omega", omega)),
                Map.of()),
            element("b", "shelf", new Position(1, 1, 5)),
            element("a", "shelf", new Position(2, 1, 5)),
            element("c", "crate", new Position(3, 1, 5)),
            element(extension("o", "fixture.other", "shelf"), new Position(4, 1, 5)));

    assertEquals(List.of("a/alpha", "a/zeta", "b/alpha", "b/zeta", "c/omega"), calls);
    assertEquals(
        List.of(
            "reports/reports.alpha.json",
            "reports/reports.omega.json",
            "reports/reports.zeta.json"),
        List.copyOf(planned.reports().keySet()));
  }

  private static ReportContributor recording(List<String> calls, String name) {
    return (element, planned) -> {
      calls.add(element.name().text() + "/" + name);

      return Report.Bool.TRUE;
    };
  }

  @Test
  void plannedHoldsTheCellsOfThePlanTheElementOwnsWithTheirContent() {
    // The cell in place is no cell of the plan, so the facet does not hold it.
    var seen = new ArrayList<String>();
    ReportContributor contributor =
        (element, planned) -> {
          Box bounds = planned.bounds();
          seen.add(
              bounds.min()
                  + " "
                  + bounds.max()
                  + " "
                  + planned.sets(new Position(2, 1, 5))
                  + " "
                  + planned.sets(new Position(3, 0, 5))
                  + " "
                  + planned.content(new Position(2, 1, 5)).block());

          return (planned.isEmpty() ? Report.Bool.TRUE : Report.Bool.FALSE);
        };

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor),
            withStoneInPlace(element("a", "shelf", new Position(2, 1, 5), new Position(4, 1, 6))));

    assertEquals(
        List.of("Position[x=2, y=1, z=5] Position[x=4, y=1, z=6] true false " + DIRT), seen);
    assertEquals("{\"a\":false}", text(planned, "reports/reports.look.json"));
  }

  @Test
  void plannedHoldsACoOwnedCellWithItsPropertiesForTheOwnerAndTheCoOwner() {
    // Two overlays of a mergeable block merge into one cell, which alpha owns and
    // beta co-owns. Both see it, with the merged properties and
    // the one outside the merge at its default.
    Position at = new Position(2, 1, 5);
    var seen = new TreeMap<String, String>();
    ReportContributor contributor =
        (element, planned) -> {
          seen.put(
              element.name().text(),
              planned.sets(new Position(2, 1, 5))
                  + " "
                  + planned.content(new Position(2, 1, 5)).block()
                  + " "
                  + planned.content(new Position(2, 1, 5)).properties());

          return Report.Bool.TRUE;
        };

    CellPlanner.Planned planned =
        plan(
            new Reports(List.of(registered("shelf", "look", contributor)), Map.of()),
            Rules.NONE,
            withLamp(),
            Map.of(LAMP, List.of("north", "east")),
            lamp("beta", at, Map.of("east", "true")),
            lamp("alpha", at, Map.of("north", "true")));

    assertEquals(
        Map.of(
            "alpha", "true " + LAMP + " {east=true, north=true, tint=red}",
            "beta", "true " + LAMP + " {east=true, north=true, tint=red}"),
        seen);
    assertEquals(List.of("beta"), planned.cells().getFirst().coOwners());
  }

  @Test
  void plannedHoldsAClearCellAsAirWithNoProperties() {
    // An air cell the element owns, over the stone of the snapshot, is a `clear`
    // cell of the plan.
    var seen = new ArrayList<String>();
    ReportContributor contributor =
        (element, planned) -> {
          seen.add(
              planned.sets(new Position(3, 0, 5))
                  + " "
                  + planned.content(new Position(3, 0, 5)).block()
                  + " "
                  + planned.content(new Position(3, 0, 5)).properties());

          return Report.Bool.TRUE;
        };

    var owner = new PlanCell.Owner("a", new PlanCell.Role("reports:body", "envelope", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        new Position(3, 0, 5),
        new Lowered.SetCell(
            "minecraft:air",
            Map.of(),
            Optional.of(owner),
            Lowered.Standing.ENVELOPE,
            Optional.empty()));

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor),
            PlanData.composed(extension("a", COMPONENT, "shelf"), cells, false));

    assertEquals(1, planned.cells().size());
    assertTrue(PlanData.clears(planned.cells().getFirst()));
    assertEquals(List.of("true minecraft:air {}"), seen);
  }

  @Test
  void rulesAndContributorsReceiveTheKindsMemberAndFieldDefaults() {
    var rise = Member.optional(new Name("rise"), Member.Type.INTEGER);
    var side = Member.optional(Member.choice(new Name("side"), "left", "right"));
    var rows = Member.records(new Name("rows"), side);
    var presentation =
        List.of(
            rise.withPresentation(MemberPresentation.builder().defaultValue(7L).build()),
            rows.withPresentation(MemberPresentation.builder().build())
                .withFields(
                    side.withPresentation(
                        MemberPresentation.builder().defaultValue("right").build())));
    var members = List.of(rise, rows);

    var seen = new ArrayList<Long>();
    Rule rule =
        (element, view) -> {
          seen.add(readDefaults(element, rise, rows, side));
          return List.of();
        };
    ReportContributor contributor =
        (element, planned) -> number(readDefaults(element, rise, rows, side));
    var checker =
        new Rules.Registered(
            COMPONENT, "shelf", "check", 1, rule, members, List.of(), presentation);
    var reporter =
        new Reports.Registered(
            COMPONENT, "shelf", "look", contributor, members, List.of(), presentation);

    var extension =
        new Site.Extension(
            "a",
            new Place.Position("a.ae", 2, 7),
            COMPONENT,
            "shelf",
            Map.of("rows", new Site.MemberValue.RecordsValue(List.of(Map.of()))),
            Map.of());
    var planned =
        plan(
            new Reports(List.of(reporter), Map.of()),
            new Rules(List.of(checker), Map.of()),
            PlanData.registry(),
            Map.of(),
            element(extension, new Position(2, 1, 5)));

    // Rise is 7 and the zero-based index of right is 1.
    assertEquals(List.of(8L), seen);
    assertEquals("{\"a\":8}", text(planned, "reports/reports.look.json"));
  }

  private static long readDefaults(Element element, Member rise, Member rows, Member side) {
    var row = element.record(rows.name(), 0);
    return element.integerOrDefault(rise) + row.choiceOrDefault(side);
  }

  @Test
  void contributorsRunAfterTheRulesAndNoneRunWhenARuleThrows() {
    // The contributors are called after the conditions and the rules are evaluated.
    var calls = new ArrayList<String>();
    ReportContributor contributor =
        (element, planned) -> {
          calls.add("contributor " + element.name().text());

          return Report.Bool.TRUE;
        };

    var rule =
        new Rules.Registered(
            COMPONENT,
            "shelf",
            "check",
            1,
            (element, view) -> {
              calls.add("rule " + element.name().text());

              return List.of();
            },
            List.of(),
            List.of(),
            List.of());
    var bomb =
        new Rules.Registered(
            COMPONENT,
            "shelf",
            "explode",
            1,
            (element, view) -> {
              throw new IllegalStateException("the rule failed");
            },
            List.of(),
            List.of(),
            List.of());

    var reports = new Reports(List.of(registered("shelf", "look", contributor)), Map.of());
    Lowered.Composed shelf = element("a", "shelf", new Position(2, 1, 5));

    plan(reports, new Rules(List.of(rule), Map.of()), PlanData.registry(), Map.of(), shelf);

    assertEquals(List.of("rule a", "contributor a"), calls);

    calls.clear();

    assertThrows(
        IllegalStateException.class,
        () ->
            plan(
                reports,
                new Rules(List.of(rule, bomb), Map.of()),
                PlanData.registry(),
                Map.of(),
                shelf));

    assertEquals(List.of("rule a"), calls);
  }

  @Test
  void aContributorIsNotCalledForAnElementWithNoCellInThePlan() {
    // `a` sets only a cell that is in place already, `b` sets no cell, and neither is held out. A
    // facet with no cell has no bounds, so the contributor is called for `c` alone.
    var calls = new ArrayList<String>();
    ReportContributor contributor = recording(calls, "look");

    Lowered.Composed inPlace = element(extension("a", COMPONENT, "shelf"), "minecraft:stone");

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor),
            withStoneInPlace(inPlace),
            element("b", "shelf"),
            element("c", "shelf", new Position(1, 1, 5)));

    assertEquals(List.of("c/look"), calls);
    assertEquals("{\"c\":true}", text(planned, "reports/reports.look.json"));
    assertEquals(
        List.of("AE5007 nothing_written a", "AE5007 sets_no_cells b"),
        CellPlannerFixtures.described(planned));
  }

  @Test
  void aContributorThatWasNeverCalledWritesNoFile() {
    // The one element sets no cell, so the contributor is called for nothing and has no file, not
    // even one that holds no member.
    var calls = new ArrayList<String>();
    ReportContributor contributor = recording(calls, "look");

    CellPlanner.Planned planned =
        plan(registered("shelf", "look", contributor), element("b", "shelf"));

    assertEquals(List.of(), calls);
    assertEquals(Map.of(), planned.reports());
  }

  @Test
  void aContributorIsNotCalledForAnElementThatLostEveryCellItSetsToAnother() {
    // `hill` sets the one cell that `wall` takes, and the air there is neither element's content,
    // so
    // `hill` has no cell in the plan and `wall` writes the cell.
    var calls = new ArrayList<String>();
    ReportContributor contributor = recording(calls, "look");
    var owner = new PlanCell.Owner("hill", new PlanCell.Role("reports:body", "envelope", false));
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        new Position(1, 1, 5),
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.of(owner),
            Lowered.Standing.ENVELOPE,
            Optional.empty()));
    Lowered.Composed hill = PlanData.composed(extension("hill", COMPONENT, "shelf"), cells, false);

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor),
            hill,
            element("wall", "shelf", new Position(1, 1, 5)));

    assertEquals(List.of("wall/look"), calls);
    assertEquals(1, planned.cells().size());
    assertEquals(List.of(), CellPlannerFixtures.described(planned));
  }

  @Test
  void theFileIsOneObjectByElementNameWithTheKeysOfEveryObjectInCodePointOrder() {
    // The contributor's map iterates in the reverse of code point order.
    ReportContributor contributor =
        (element, planned) -> {
          var members = new LinkedHashMap<String, Report>();
          members.put("b", new Report.Str("x\ny"));
          members.put("a", new Report.Arr(List.of(number(-1), Report.Bool.FALSE)));
          members.put("B", new Report.Obj(Map.of()));

          return new Report.Obj(members);
        };

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor),
            element("z", "shelf", new Position(1, 1, 5)),
            element("y", "shelf", new Position(2, 1, 5)));

    assertEquals(
        "{\"y\":{\"B\":{},\"a\":[-1,false],\"b\":\"x\\ny\"},"
            + "\"z\":{\"B\":{},\"a\":[-1,false],\"b\":\"x\\ny\"}}",
        text(planned, "reports/reports.look.json"));
  }

  @Test
  void theFileIsNamedByTheLastSegmentOfTheComponentIdAndTheContributor() {
    ReportContributor contributor = (element, planned) -> Report.Bool.TRUE;

    CellPlanner.Planned planned =
        plan(
            registered("fixture.deep.tools", "shelf", "look", contributor),
            element(extension("a", "fixture.deep.tools", "shelf"), new Position(1, 1, 5)));

    assertEquals(List.of("reports/tools.look.json"), List.copyOf(planned.reports().keySet()));
  }

  @Test
  void aPlanWhoseContributorsWereCalledForNoElementHasNoFile() {
    // No element of the kind, an element held out, and no contributor at all.
    ReportContributor contributor = (element, planned) -> Report.Bool.TRUE;
    Lowered.Composed outside =
        PlanData.composed(
            extension("h", COMPONENT, "shelf"), new TreeMap<>(Coordinates.BOTTOM_UP), true);

    assertEquals(
        Map.of(), plan(registered("shelf", "look", contributor), element("a", "crate")).reports());
    assertEquals(Map.of(), plan(registered("shelf", "look", contributor), outside).reports());
    assertEquals(
        Map.of(), plan(Reports.NONE, element("a", "shelf", new Position(1, 1, 5))).reports());
  }

  @Test
  void aContributorRaisesNoFinding() {
    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", (element, facet) -> new Report.Str("a finding")),
            element("a", "shelf", new Position(1, 1, 5)));

    assertEquals(List.of(), planned.findings());
    assertFalse(planned.cells().isEmpty());
  }

  @Test
  void aPlanWithReportFilesStillSaysWhatItLeavesFloating() {
    // Above the floor, with nothing under it.
    var at = new Position(1, 5, 5);

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", (element, facet) -> new Report.Str("a report")),
            element("a", "shelf", at));

    assertFalse(planned.reports().isEmpty());
    assertEquals(List.of(List.of(at)), planned.floating());
  }

  @Test
  void whatAContributorThrowsEndsThePlanUnchanged() {
    ReportContributor throwing =
        (element, planned) -> {
          throw new IllegalStateException("the contributor failed");
        };
    ReportContributor empty = (element, planned) -> null;

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                plan(
                    registered("shelf", "look", throwing),
                    element("a", "shelf", new Position(1, 1, 5))));

    assertEquals("the contributor failed", thrown.getMessage());

    assertThrows(
        NullPointerException.class,
        () ->
            plan(registered("shelf", "look", empty), element("a", "shelf", new Position(1, 1, 5))));
  }

  @Test
  void aStringWithALoneSurrogateLeavesItsElementOutOfTheReport() {
    List<ReportContributor> broken =
        List.of(
            (element, planned) -> new Report.Str("\ud800"),
            (element, planned) -> new Report.Obj(Map.of("\udc00", Report.Bool.TRUE)));

    for (ReportContributor contributor : broken) {
      CellPlanner.Planned planned =
          plan(
              registered("shelf", "look", contributor),
              element("a", "shelf", new Position(1, 1, 5)));

      assertEquals(
          List.of(Cause.MALFORMED_REPORT),
          planned.findings().stream().map(Finding::cause).toList());
      assertFalse(planned.cells().isEmpty());
      assertEquals("{}", text(planned, "reports/reports.look.json"));
    }
  }

  @Test
  void theConversionOfAnObjectNamesTheFirstBadMemberInKeyOrderOnEveryRun() {
    // Forty members whose strings each hold a lone surrogate at an index of their own: the member
    // under "m0" at index 0, the one under "m1" at index 1, and so on. A map copy iterates in an
    // order that differs from run to run, so a conversion that stopped at the first bad member in
    // that order would name a different index on different runs.
    var members = new HashMap<String, Report>();

    for (int i = 0; i < 40; i++) {
      members.put("m" + i, new Report.Str("x".repeat(i) + "\ud800"));
    }

    var refused =
        assertThrows(
            IllegalArgumentException.class,
            () -> Reports.json(new Report.Obj(Map.copyOf(members))));

    assertEquals(
        "the string holds a lone surrogate at index 0, which a JSON string cannot hold",
        refused.getMessage());
  }

  @Test
  void aReportWhoseFileWouldNestDeeperThan512EndsThePlan() {
    // The file's own object is the first level, so a report may nest 511.
    CellPlanner.Planned within =
        plan(
            registered("shelf", "look", (element, planned) -> nested(511)),
            element("a", "shelf", new Position(1, 1, 5)));

    assertTrue(text(within, "reports/reports.look.json").startsWith("{\"a\":[[[["));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            plan(
                registered("shelf", "look", (element, planned) -> nested(512)),
                element("a", "shelf", new Position(1, 1, 5))));
  }

  @Test
  void aVeryDeepReportIsRefusedBeforeItOverflowsTheStack() {
    // Refused as an IllegalArgumentException, not a StackOverflowError.
    assertThrows(
        IllegalArgumentException.class,
        () ->
            plan(
                registered("shelf", "look", (element, planned) -> nested(200_000)),
                element("a", "shelf", new Position(1, 1, 5))));
  }

  @Test
  void aFileLargerThanOneMebibyteEndsThePlan() {
    // `{"a":"` and `"}` are 8 bytes, so a string of 1 MiB less 8 bytes just fits.
    String fits = "x".repeat((1 << 20) - 8);

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", (element, facet) -> new Report.Str(fits)),
            element("a", "shelf", new Position(1, 1, 5)));

    assertEquals(1 << 20, planned.reports().get("reports/reports.look.json").length);

    assertThrows(
        IllegalArgumentException.class,
        () ->
            plan(
                registered("shelf", "look", (element, facet) -> new Report.Str(fits + "x")),
                element("a", "shelf", new Position(1, 1, 5))));
  }

  @Test
  void aContributorGetsTheMembersOfItsElementsKindAndNoFeature() {
    // The element is the rule's element, which reads members and has no read.
    ReportContributor contributor =
        (element, planned) -> {
          assertThrows(
              IllegalArgumentException.class,
              () -> element.feature(new Name("on"), new Name("level")));
          assertThrows(
              IllegalArgumentException.class,
              () -> element.facet(new Name("on"), new RoleName("reports:body")));

          return new Report.Str(element.name().text());
        };

    CellPlanner.Planned planned =
        plan(
            registered("shelf", "look", contributor), element("a", "shelf", new Position(1, 1, 5)));

    assertEquals("{\"a\":\"a\"}", text(planned, "reports/reports.look.json"));
  }

  private static final String WATER = "minecraft:water";
  private static final String SLAB = "test:slab";

  private static final BlockState PLANNED_DIRT = new BlockState(DIRT, Map.of());
  private static final BlockState OPEN_AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState SOURCE_WATER = new BlockState(WATER, Map.of("level", "0"));
  private static final BlockState WET_SLAB =
      new BlockState(SLAB, Map.of("type", "bottom", "waterlogged", "true"));

  // The cells of the lowest layer of the pool that are not stone.
  private static final Position WATER_AT = new Position(1, 0, 5);
  private static final Position SLAB_AT = new Position(2, 0, 5);
  private static final Position MORE_WATER_AT = new Position(4, 0, 5);

  // The floor with water at two cells of its stone layer and a waterlogged slab at a third.
  private static StoredSnapshot pool() {
    // A palette lists its entries in the order the runs first use them.
    var palette = List.of(PlanData.STONE, content(SOURCE_WATER), content(WET_SLAB), PlanData.AIR);
    var runs =
        List.of(
            new SnapshotChunk.Run(0, 81),
            new SnapshotChunk.Run(1, 1),
            new SnapshotChunk.Run(2, 1),
            new SnapshotChunk.Run(0, 1),
            new SnapshotChunk.Run(1, 1),
            new SnapshotChunk.Run(0, 171),
            new SnapshotChunk.Run(3, 256 * 15));

    return PlanData.snapshot(
        0, 0, 1, 1, List.of(new SnapshotChunk.Ok(new ChunkPos(0, 0), palette, runs)));
  }

  private static Content content(BlockState state) {
    return new Content.Plain(state.block(), state.properties());
  }

  // The registry of `withLamp()` with the blocks the pool holds.
  private static Registry withPool() {
    var blocks = new LinkedHashMap<>(withLamp().blocks());
    var level = new Registry.States(Map.of("level", List.of("0", "1")), Map.of("level", "0"));
    var half =
        new Registry.States(
            Map.of("type", List.of("bottom", "top"), "waterlogged", List.of("true", "false")),
            Map.of("type", "bottom", "waterlogged", "false"));
    blocks.put(WATER, new Registry.Family("minecraft", level, RegistryFixtures.plain()));
    blocks.put(SLAB, new Registry.Family("test", half, RegistryFixtures.plain()));

    return new Registry("1.20.1", Map.of("minecraft", "1.20.1", "test", "1"), blocks);
  }

  // The element with one more set cell of air that no element owns, as a clear and the air of an
  // `EARTH` part are.
  private static Lowered.Composed withClear(Lowered.Composed element, Position at) {
    return with(
        element,
        at,
        new Lowered.SetCell(
            "minecraft:air", Map.of(), Optional.empty(), Lowered.Standing.AIR, Optional.empty()));
  }

  private static Lowered.Composed with(
      Lowered.Composed element, Position at, Lowered.SetCell cell) {
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.putAll(element.cells());
    cells.put(at, cell);

    return PlanData.composed(element.element(), cells, false);
  }

  /// What the two facets of one call hold.
  private record Seen(Map<Position, BlockState> planned, Map<Position, BlockState> replaced) {}

  // The cells of a facet with their content, walked by position as a component reads one.
  private static Map<Position, BlockState> walked(Facet facet) {
    var cells = new TreeMap<Position, BlockState>(Coordinates.BOTTOM_UP);
    Box box = facet.bounds();

    for (long y = box.min().y(); y <= box.max().y(); y++) {
      for (long z = box.min().z(); z <= box.max().z(); z++) {
        for (long x = box.min().x(); x <= box.max().x(); x++) {
          var at = new Position(x, y, z);
          if (facet.sets(at)) {
            cells.put(at, facet.content(at));
          }
        }
      }
    }

    return cells;
  }

  // Plans over the pool and gives what a contributor that reads the replaced cells saw, by element.
  private static Map<String, Seen> seenOverPool(Lowered... lowered) {
    var seen = new TreeMap<String, Seen>();
    var contributor =
        new ReportContributor() {
          @Override
          public Report contribute(Element element, Facet planned) {
            throw new AssertionError("the plan calls the method of three arguments");
          }

          @Override
          public Report contribute(Element element, Facet planned, Facet replaced) {
            seen.put(element.name().text(), new Seen(walked(planned), walked(replaced)));

            return Report.Bool.TRUE;
          }
        };

    plan(
        new Reports(List.of(registered("shelf", "look", contributor)), Map.of()),
        Rules.NONE,
        new CellPlanner.Stored(pool(), withPool()),
        Map.of(LAMP, List.of("north", "east")),
        lowered);

    return seen;
  }

  @Test
  void replacedHoldsEachOwnedCellWithTheBlockAndPropertiesOfTheSnapshot() {
    // The stone at [3, 0, 5] is in place already, so it is in neither facet.
    var open = new Position(2, 1, 5);

    var seen =
        seenOverPool(withStoneInPlace(element("a", "shelf", WATER_AT, SLAB_AT, open))).get("a");

    assertEquals(
        Map.of(WATER_AT, PLANNED_DIRT, SLAB_AT, PLANNED_DIRT, open, PLANNED_DIRT), seen.planned());
    assertEquals(
        Map.of(WATER_AT, SOURCE_WATER, SLAB_AT, WET_SLAB, open, OPEN_AIR), seen.replaced());
  }

  @Test
  void replacedHoldsTheUnownedClearsOfTheElementThatWritesThem() {
    // The writes are attributed before they are sorted from the bottom up, where the clear of `b`
    // lies between the two writes of `a`. The clear of a cell that is air already is in neither.
    var ofA = new Position(2, 1, 5);
    var ofB = new Position(8, 1, 0);
    var a = withClear(withClear(element("a", "shelf", ofA), WATER_AT), new Position(6, 1, 5));
    var b = withClear(element("b", "shelf", ofB), MORE_WATER_AT);

    var seen = seenOverPool(a, b);

    assertEquals(Map.of(ofA, PLANNED_DIRT), seen.get("a").planned());
    assertEquals(Map.of(WATER_AT, SOURCE_WATER, ofA, OPEN_AIR), seen.get("a").replaced());
    assertEquals(Map.of(ofB, PLANNED_DIRT), seen.get("b").planned());
    assertEquals(Map.of(MORE_WATER_AT, SOURCE_WATER, ofB, OPEN_AIR), seen.get("b").replaced());
  }

  @Test
  void aFillOfEarthIsInBothFacets() {
    var fill =
        new Lowered.SetCell(
            DIRT,
            Map.of(),
            Optional.of(
                new PlanCell.Owner("a", new PlanCell.Role("reports:earth", "earth", false))),
            Lowered.Standing.FIRM_EARTH,
            Optional.empty());

    var seen = seenOverPool(with(element("a", "shelf"), WATER_AT, fill)).get("a");

    assertEquals(Map.of(WATER_AT, PLANNED_DIRT), seen.planned());
    assertEquals(Map.of(WATER_AT, SOURCE_WATER), seen.replaced());
  }

  @Test
  void replacedHoldsACoOwnedCellForTheOwnerAndTheCoOwner() {
    var seen =
        seenOverPool(
            lamp("beta", WATER_AT, Map.of("east", "true")),
            lamp("alpha", WATER_AT, Map.of("north", "true")));

    assertEquals(Map.of(WATER_AT, SOURCE_WATER), seen.get("alpha").replaced());
    assertEquals(Map.of(WATER_AT, SOURCE_WATER), seen.get("beta").replaced());
  }

  @Test
  void replacedLeavesOutACellTheElementLostAndOneOnlyAnotherElementWrites() {
    // `wall` takes the cell `hill` sets at envelope standing and the one `hill` clears, and of the
    // two elements that clear one cell the first by name writes it.
    var ofHill = new Position(2, 1, 5);
    var envelope =
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.of(
                new PlanCell.Owner("hill", new PlanCell.Role("reports:body", "envelope", false))),
            Lowered.Standing.ENVELOPE,
            Optional.empty());
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.putAll(element("hill", "shelf", ofHill).cells());
    cells.put(WATER_AT, envelope);
    var hill =
        withClear(
            withClear(
                PlanData.composed(extension("hill", COMPONENT, "shelf"), cells, false), SLAB_AT),
            MORE_WATER_AT);
    var wall = withClear(element("wall", "shelf", WATER_AT, SLAB_AT), MORE_WATER_AT);

    var seen = seenOverPool(wall, hill);

    assertEquals(
        Map.of(ofHill, OPEN_AIR, MORE_WATER_AT, SOURCE_WATER), seen.get("hill").replaced());
    assertEquals(Map.of(WATER_AT, SOURCE_WATER, SLAB_AT, WET_SLAB), seen.get("wall").replaced());
  }

  @Test
  void anElementWhoseOnlyWritesHaveNoOwnerGetsNoReport() {
    var calls = new ArrayList<String>();
    Lowered.Composed cut = withClear(element("a", "shelf"), WATER_AT);

    CellPlanner.Planned planned =
        plan(
            new Reports(List.of(registered("shelf", "look", recording(calls, "look"))), Map.of()),
            Rules.NONE,
            new CellPlanner.Stored(pool(), withPool()),
            Map.of(),
            cut);

    assertEquals(1, planned.cells().size());
    assertEquals(List.of(), calls);
    assertEquals(Map.of(), planned.reports());
  }

  @Test
  void aContributorOfTwoArgumentsIsGivenThePlannedCellsAndKeepsItsBytes() {
    // The unowned clear is replaced but not planned, so this contributor does not see it.
    ReportContributor contributor =
        (element, planned) ->
            new Report.Arr(
                List.of(
                    number(planned.bounds().min().x()),
                    number(planned.bounds().max().x()),
                    planned.sets(WATER_AT) ? Report.Bool.TRUE : Report.Bool.FALSE));

    CellPlanner.Planned planned =
        plan(
            new Reports(List.of(registered("shelf", "look", contributor)), Map.of()),
            Rules.NONE,
            new CellPlanner.Stored(pool(), withPool()),
            Map.of(),
            withClear(element("a", "shelf", new Position(2, 1, 5)), WATER_AT));

    assertEquals(2, planned.cells().size());
    assertEquals("{\"a\":[2,2,false]}", text(planned, "reports/reports.look.json"));
  }

  @Test
  void theFacetOfAnEmptyPlanHasNoBounds() {
    // The facet reads as the API says of an empty facet.
    var facet = new ReportFacet(new TreeMap<Position, BlockState>(Coordinates.BOTTOM_UP));
    Facet empty = facet;

    assertTrue(empty.isEmpty());
    assertThrows(IllegalStateException.class, empty::bounds);
    assertThrows(NullPointerException.class, () -> empty.sets(null));
    assertThrows(IllegalArgumentException.class, () -> empty.content(new Position(0, 0, 0)));
  }
}
