package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// A kind whose lowerer is the data-only marker is kept as a kind of its members alone, however it
/// was built, and its elements plan without any finding for writing nothing.
class DataOnlyRegistrationTest {
  private static final Name BEAM = new Name("beam");
  private static final Name PEER_NAME = new Name("peer");
  private static final Name LEVEL_NAME = new Name("level");
  private static final Member PEER = new Member(PEER_NAME, Member.Type.ELEMENT);
  private static final Member LEVEL = new Member(LEVEL_NAME, Member.Type.INTEGER);
  private static final Member AT = new Member(new Name("at"), Member.Type.BOX);
  private static final Read PEER_LEVEL = new Read.OfFeature(PEER_NAME, LEVEL_NAME);
  private static final Lowerer MARKER = ElementKind.dataOnly(BEAM, List.of()).lowerer();
  private static final Lowerer OTHER = _ -> List.of();

  private static Recorder.Kind recordedDataOnly(
      List<Member> members, List<Member> features, List<Read> reads) {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(BEAM, members, features, reads, MARKER));

    assertEquals(Set.of(), recorder.refused());
    return recorder.accepted().get("beam");
  }

  private static void assertKeptAsMembersAlone(
      List<Member> members, List<Member> features, List<Read> reads) {
    Recorder.Kind kind = recordedDataOnly(members, features, reads);

    assertEquals(members, kind.members());
    assertEquals(List.of(), kind.features());
    assertEquals(List.of(), kind.reads());
    assertEquals(new Lowers.DataOnly(), kind.lowers());
  }

  private static Set<Recorder.Refusal> refusedWithOtherLowerer(
      List<Member> members, List<Member> features, List<Read> reads) {
    var recorder = new Recorder("shapes");
    recorder.elementKind(new ElementKind(BEAM, members, features, reads, OTHER));
    return recorder.refused();
  }

  @Test
  void twoFeaturesOfOneNameAreIgnoredForADataOnlyKindAndRefusedForAnother() {
    assertKeptAsMembersAlone(List.of(), List.of(LEVEL, LEVEL), List.of());
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.DUPLICATE_FEATURE, "beam")),
        refusedWithOtherLowerer(List.of(), List.of(LEVEL, LEVEL), List.of()));
  }

  @Test
  void aFeatureOfTypeElementIsIgnoredForADataOnlyKindAndRefusedForAnother() {
    assertKeptAsMembersAlone(List.of(), List.of(PEER), List.of());
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.ELEMENT_FEATURE, "beam")),
        refusedWithOtherLowerer(List.of(), List.of(PEER), List.of()));
  }

  @Test
  void aValidFeatureIsNotKeptByADataOnlyKind() {
    assertKeptAsMembersAlone(List.of(AT), List.of(LEVEL), List.of());
    assertEquals(Set.of(), refusedWithOtherLowerer(List.of(AT), List.of(LEVEL), List.of()));
  }

  @Test
  void aDataOnlyKindKeepsItsDataFileMemberAndIgnoresItsDataFileFeature() {
    var file = new Member(new Name("profile"), Member.Type.DATA_FILE);

    assertKeptAsMembersAlone(List.of(file), List.of(file), List.of());
  }

  @Test
  void readsAreNotKeptByADataOnlyKindWhetherOrNotTheyAreValid() {
    assertKeptAsMembersAlone(List.of(PEER), List.of(), List.of(PEER_LEVEL));
    assertKeptAsMembersAlone(List.of(AT), List.of(), List.of(PEER_LEVEL));
    assertKeptAsMembersAlone(List.of(PEER), List.of(), List.of(PEER_LEVEL, PEER_LEVEL));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.NOT_ELEMENT_MEMBER, "beam")),
        refusedWithOtherLowerer(List.of(AT), List.of(), List.of(PEER_LEVEL)));
    assertEquals(
        Set.of(new Recorder.Refusal(Cause.DUPLICATE_READ, "beam")),
        refusedWithOtherLowerer(List.of(PEER), List.of(), List.of(PEER_LEVEL, PEER_LEVEL)));
  }

  @Test
  void aDataOnlyKindGoesFromTheRecorderToAPlanWithNoLowererAndNoFinding() throws Exception {
    var recorder = new Recorder("shapes");
    recorder.elementKind(ElementKind.dataOnly(BEAM, List.of(AT)));
    Recorder.Kind kind = recorder.accepted().get("beam");
    assertEquals(Set.of(), recorder.refused());
    assertEquals(new Lowers.DataOnly(), kind.lowers());

    var registration =
        new Registration(
            "beam",
            "fixture.shapes",
            kind.members(),
            kind.features(),
            kind.reads(),
            kind.lowers(),
            new TreeMap<String, Role>());
    var element =
        new Site.Extension(
            "span",
            new Place.Position("span.ae", 1, 1),
            "fixture.shapes",
            "beam",
            Map.of(),
            Map.of());
    var site =
        new Site(
            "minecraft:overworld",
            new Box(new Position(0, 0, 0), new Position(7, 7, 7)),
            List.of(),
            List.of(element),
            List.of(),
            List.of());
    var snapshot = PlanData.airChunk();
    var registry = PlanData.registry();

    List<Lowered> lowered =
        Lowering.lower(
            List.of(registration),
            new Lowering.Inputs(site, snapshot, registry, Map.of(), Map.of(), Map.of()));
    var composed = assertInstanceOf(Lowered.Composed.class, lowered.getFirst());
    CellPlanner.Planned planned =
        CellPlanner.plan(
            new CellPlanner.SiteInput(site, lowered),
            new CellPlanner.Stored(snapshot, registry),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE));

    assertTrue(composed.expectsNoCells());
    assertEquals(Map.of(), composed.cells());
    assertEquals(List.of(), registration.lower(null));
    assertEquals(
        List.of(),
        planned.findings().stream()
            .map(finding -> assertInstanceOf(Finding.Named.class, finding))
            .filter(finding -> finding.code() == Code.PLAN_UNCHANGED)
            .toList());
  }
}
