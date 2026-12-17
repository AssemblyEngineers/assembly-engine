package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.element.ElementData;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Pins what the plan makes of a rule or a report contributor that reads a required setting the
/// site wrote no block for: the element is refused with a finding of `AE3510` that keeps its cells
/// and loses its `AE5007`, the call that threw the exception of the read ends and the others go on,
/// the first refusal of an element stands, and any other exception ends the plan.
class SettingRefusalsTest {
  private static final String COMPONENT = "fixture.settings";
  private static final Name RADIUS = new Name("min_radius");
  private static final Name DEPTH = new Name("depth");
  private static final Name SPARE = new Name("spare");
  private static final SettingsDeclaration GROUP =
      new SettingsDeclaration(
          new Name("transport"),
          List.of(
              Member.required(RADIUS, Member.Type.INTEGER),
              Member.required(DEPTH, Member.Type.INTEGER),
              Member.optional(SPARE, Member.Type.INTEGER)));
  private static final GroupSettings NO_BLOCK =
      new GroupSettings(Map.of(COMPONENT, GROUP), Map.of());

  private static Site.Extension extension(String name) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 2, 7), COMPONENT, "shelf", Map.of(), Map.of());
  }

  // An element whose one cell is at [x, 1, 5] and not in place, so it is planned.
  private static Lowered.Composed built(String name, long x) {
    return element(name, "minecraft:dirt", new Position(x, 1, 5));
  }

  // An element whose one cell is stone the snapshot holds already, so it writes nothing.
  private static Lowered.Composed inPlace(String name, long x) {
    return element(name, "minecraft:stone", new Position(x, 0, 5));
  }

  private static Lowered.Composed element(String name, String block, Position cell) {
    var owner = new PlanCell.Owner(name, new PlanCell.Role("fixture:body", "body", false));
    var set = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    set.put(
        cell,
        new Lowered.SetCell(
            block, Map.of(), Optional.of(owner), Lowered.Standing.STRUCTURE, Optional.empty()));
    return PlanData.composed(extension(name), set, false);
  }

  private static Rules.Registered rule(String name, Rule rule) {
    return new Rules.Registered(COMPONENT, "shelf", name, 1, rule, List.of(), List.of(), List.of());
  }

  private static Reports.Registered report(String name, ReportContributor contributor) {
    return new Reports.Registered(
        COMPONENT, "shelf", name, contributor, List.of(), List.of(), List.of());
  }

  private static CellPlanner.Planned plan(
      List<Rules.Registered> rules, List<Reports.Registered> reports, Lowered... lowered) {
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
        new CellPlanner.Stored(SupportedFloor.snapshot(), PlanData.registry()),
        new FamilyDeclarations(
            Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of()),
        new CellPlanner.Declared(
            Conditions.NONE,
            new Rules(rules, ElementData.raw(Map.of()), NO_BLOCK),
            new Reports(reports, ElementData.raw(Map.of()), NO_BLOCK)));
  }

  private static List<String> messages(CellPlanner.Planned planned) {
    return planned.findings().stream().map(finding -> finding.message()).toList();
  }

  @Test
  void aRuleThatLetsTheExceptionOfARequiredReadLeaveItRefusesTheElementAndKeepsItsCells() {
    var calls = new ArrayList<String>();
    Rule reads =
        (element, view) -> {
          calls.add("reads " + element.name().text());
          element.setting(RADIUS).integer();
          calls.add("never");
          return List.of("a problem");
        };
    Rule later =
        (element, view) -> {
          calls.add("later " + element.name().text());
          return List.of();
        };

    CellPlanner.Planned planned =
        plan(List.of(rule("reads", reads), rule("zlater", later)), List.of(), built("a", 1));

    // The call ended at the read, so it found no problem, and the element's other rule was called.
    assertEquals(List.of("reads a", "later a"), calls);
    assertEquals(
        List.of("AE3510 missing_setting min_radius in settings transport"),
        CellPlannerFixtures.described(planned));
    assertEquals(
        List.of(
            "An element cannot be lowered: missing_setting: min_radius in settings transport is required."),
        messages(planned));
    assertEquals(
        new Place.Position("a.ae", 2, 7),
        planned.findings().getFirst().place(),
        "the finding is placed at the element's name");
    assertEquals(1, planned.cells().size(), "the element keeps its cell");
  }

  @Test
  void anElementARuleRefusedGetsNoFindingOfAnElementThatWroteNothing() {
    Rule reads =
        (element, view) -> {
          if (element.name().text().equals("a")) {
            element.setting(DEPTH).integer();
          }
          return List.of();
        };

    CellPlanner.Planned planned =
        plan(List.of(rule("reads", reads)), List.of(), inPlace("a", 3), inPlace("b", 4));

    assertEquals(
        List.of("AE3510 missing_setting depth in settings transport", "AE5007 nothing_written b"),
        CellPlannerFixtures.described(planned));
  }

  @Test
  void aContributorThatLetsTheExceptionOfARequiredReadLeaveItWritesNoReportForTheElement() {
    ReportContributor reads =
        (element, planned) -> {
          if (element.name().text().equals("a")) {
            element.setting(RADIUS).integer();
          }
          return Report.Bool.TRUE;
        };

    CellPlanner.Planned planned =
        plan(List.of(), List.of(report("look", reads)), built("a", 1), built("b", 3));

    assertEquals(
        List.of("AE3510 missing_setting min_radius in settings transport"),
        CellPlannerFixtures.described(planned));
    assertEquals(
        "{\"b\":true}",
        new String(planned.reports().get("reports/settings.look.json"), StandardCharsets.UTF_8));
    assertEquals(2, planned.cells().size(), "both elements keep their cells");
  }

  @Test
  void aContributorWhoseOnlyCallEndedStillWritesItsFileWithNoMember() {
    ReportContributor reads =
        (element, planned) -> {
          element.setting(RADIUS).integer();
          return Report.Bool.TRUE;
        };

    CellPlanner.Planned planned = plan(List.of(), List.of(report("look", reads)), built("a", 1));

    assertEquals(
        List.of("AE3510 missing_setting min_radius in settings transport"),
        CellPlannerFixtures.described(planned));
    // The contributor was called once, so its file exists, and no call returned, so it holds no
    // member.
    assertEquals(Set.of("reports/settings.look.json"), planned.reports().keySet());
    assertEquals(
        "{}",
        new String(planned.reports().get("reports/settings.look.json"), StandardCharsets.UTF_8));
  }

  @Test
  void theFirstRefusalOfAnElementStandsWhicheverCallMadeIt() {
    Rule rule =
        (element, view) -> {
          element.setting(DEPTH).integer();
          return List.of();
        };
    ReportContributor contributor =
        (element, planned) -> {
          element.setting(RADIUS).integer();
          return Report.Bool.TRUE;
        };

    CellPlanner.Planned planned =
        plan(List.of(rule("first", rule)), List.of(report("second", contributor)), built("a", 1));

    // The rule runs first, and the contributor is called for the element all the same.
    assertEquals(
        List.of(
            "An element cannot be lowered: missing_setting: depth in settings transport is required."),
        messages(planned));
  }

  @Test
  void aRuleThatCatchesTheExceptionAndThrowsAnotherEndsThePlan() {
    Rule rule =
        (element, view) -> {
          try {
            element.setting(RADIUS).integer();
          } catch (IllegalStateException swallowed) {
            // The read has refused the element already.
          }
          throw new IllegalStateException("another");
        };

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () -> plan(List.of(rule("reads", rule)), List.of(), built("a", 1)));

    assertEquals("another", thrown.getMessage());
  }

  @Test
  void aContributorThatCatchesTheExceptionAndThrowsAnotherEndsThePlan() {
    ReportContributor contributor =
        (element, planned) -> {
          try {
            element.setting(RADIUS).integer();
          } catch (IllegalStateException swallowed) {
            // The read has refused the element already.
          }
          throw new IllegalStateException("another");
        };

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () -> plan(List.of(), List.of(report("look", contributor)), built("a", 1)));

    assertEquals("another", thrown.getMessage());
  }

  @Test
  void anExceptionTheReadOfAnotherCallThrewEndsThePlanWhenTheNextCallLetsItLeave() {
    // The first call keeps the exception of its read and the second call throws it, which is no
    // exception of that call's own reads.
    var kept = new AtomicReference<IllegalStateException>();
    Rule rule =
        (element, view) -> {
          if (element.name().text().equals("a")) {
            try {
              element.setting(RADIUS).integer();
            } catch (IllegalStateException thrown) {
              kept.set(thrown);
            }
            return List.of();
          }

          throw kept.get();
        };

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () -> plan(List.of(rule("reads", rule)), List.of(), built("a", 1), built("b", 3)));

    assertSame(kept.get(), thrown);
  }

  @Test
  void anExceptionTheReadOfAnotherCallThrewEndsThePlanWhenTheNextContributorCallLetsItLeave() {
    // The contributor twin: the call for `a` keeps the exception of its read, and the call for `b`
    // throws it, which is no exception of that call's own reads.
    var kept = new AtomicReference<IllegalStateException>();
    ReportContributor contributor =
        (element, planned) -> {
          if (element.name().text().equals("a")) {
            try {
              element.setting(RADIUS).integer();
            } catch (IllegalStateException thrown) {
              kept.set(thrown);
            }
            return Report.Bool.TRUE;
          }

          throw kept.get();
        };

    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                plan(
                    List.of(),
                    List.of(report("reads", contributor)),
                    built("a", 1),
                    built("b", 3)));

    assertSame(kept.get(), thrown);
  }

  @Test
  void theExceptionOfAnOptionalSettingTheSiteLeftOutEndsThePlanAndRefusesNothing() {
    var thrown =
        assertThrows(
            IllegalStateException.class,
            () ->
                plan(
                    List.of(
                        rule(
                            "reads",
                            (element, view) -> {
                              element.setting(SPARE).integer();
                              return List.of();
                            })),
                    List.of(),
                    built("a", 1)));

    assertFalse(thrown.getMessage().isEmpty());
  }
}
