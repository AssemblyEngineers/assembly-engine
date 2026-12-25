package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.Coordinates;
import org.junit.jupiter.api.Test;

/// Pins what the taken cells fixtures cannot write: the ways a member names an element, and an
/// element that only a report refuses.
class TakenCellsTest {
  private static final String COMPONENT = "fixture.taken";
  private static final List<String> BOTH = List.of("lamps", "bollards");

  @Test
  void anElementThatADefaultNamesIsNamed() {
    var standing = new Site.Default("bollards", new Site.MemberValue.ElementValue("bollards"));

    assertEquals(List.of(), taken(lamps(Map.of(), Map.of("host", standing))));
  }

  @Test
  void anElementThatAFieldOfARecordNamesIsNamed() {
    var stops =
        new Site.MemberValue.RecordsValue(
            List.of(Map.of("at", new Site.MemberValue.ElementValue("bollards"))));

    assertEquals(List.of(), taken(lamps(Map.of("stops", stops), Map.of())));
  }

  @Test
  void aMemberThatNamesAThirdElementLeavesThePair() {
    var on = new Site.MemberValue.ElementValue("rails");

    assertEquals(BOTH, taken(lamps(Map.of("host", on), Map.of())));
  }

  @Test
  void anElementThatOnlyAReportRefusesIsStillJudged() {
    ReportContributor unpaired = (element, planned) -> new Report.Str("\uD800");
    var reports =
        new Reports(
            List.of(
                new Reports.Registered(
                    COMPONENT, "bollards", "look", unpaired, List.of(), List.of(), List.of())),
            Map.of());

    CellPlanner.Planned planned = plan(reports, lamps(Map.of(), Map.of()));

    assertEquals(
        List.of("bollards"), named(planned, Code.LOWERING), "the report refuses the taker");
    assertEquals(BOTH, named(planned, Code.TAKEN_FROM_SOLVED));
  }

  // The elements with a finding of the pair, in the order of the plan's findings.
  private static List<String> taken(Lowered.Composed lamps) {
    return named(plan(Reports.NONE, lamps), Code.TAKEN_FROM_SOLVED);
  }

  private static List<String> named(CellPlanner.Planned planned, Code code) {
    return planned.findings().stream()
        .filter(finding -> finding.code() == code)
        .map(finding -> ((Finding.Named) finding).name())
        .toList();
  }

  // `lamps`, a solved element of stone at [1, 1, 1] with the members given, and `bollards`, of dirt
  // in that cell, written after it in the same file.
  private static CellPlanner.Planned plan(Reports reports, Lowered.Composed lamps) {
    Lowered.Composed bollards = element("bollards", 5, "minecraft:dirt", Map.of(), Map.of(), false);
    var site =
        new Site(
            "minecraft:overworld",
            PlanData.BOUNDS,
            List.of(),
            List.of(lamps.element(), bollards.element()),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, List.of(lamps, bollards)),
        new CellPlanner.Stored(PlanData.airChunk(), PlanData.registry()),
        new FamilyDeclarations(
            Map.of(), Map.of(), Map.of(), Map.of(), Set.of(), Map.of(), Map.of()),
        new CellPlanner.Declared(Conditions.NONE, Rules.NONE, reports));
  }

  private static Lowered.Composed lamps(
      Map<String, Site.MemberValue> members, Map<String, Site.Default> defaults) {
    return element("lamps", 1, "minecraft:stone", members, defaults, true);
  }

  // An extension element of the kind of its name, whose one block is at [1, 1, 1].
  private static Lowered.Composed element(
      String name,
      int line,
      String block,
      Map<String, Site.MemberValue> members,
      Map<String, Site.Default> defaults,
      boolean solved) {
    var extension =
        new Site.Extension(
            name,
            new Place.Position("main.ae", line, 7),
            COMPONENT,
            name,
            members,
            Map.of(),
            defaults);
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    cells.put(
        new Position(1, 1, 1),
        CellPlannerFixtures.set(name, "body", block, Lowered.Standing.STRUCTURE));

    return new Lowered.Composed(
        extension,
        cells,
        false,
        new TreeSet<>(Coordinates.BOTTOM_UP),
        false,
        Lowered.GuardedFill.NONE,
        false,
        solved,
        Lowered.Carrying.NONE);
  }
}
