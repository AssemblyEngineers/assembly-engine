package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EditorResult;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.core.Digests;
import org.assemblyengine.engine.plan.core.ElementBlock;
import org.assemblyengine.engine.plan.core.GroupSettings;
import org.assemblyengine.engine.plan.core.SettingRefusals;
import org.assemblyengine.engine.plan.core.SolvedData;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks planner preflight against the same captured context used by a solve.
class SolvedPlanningTest {
  private static final int ORIGIN = 0;
  private static final int UNIT = 1;
  private static final int CHANGED_MAX_X = 2;
  private static final Place.Position AT = new Place.Position("route.ae", 1, 7);
  private static final EditorResult.Box BOUNDS = new EditorResult.Box(0, 0, 0, 1, 1, 1);
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(BOUNDS, Map.of());
  private static final EditorResult.Kind KIND =
      new EditorResult.Kind(
          "a",
          "route",
          Map.of("first", "DATA_FILE", "second", "DATA_FILE"),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of("first", "second"),
          Map.of(),
          Map.of(),
          Optional.of(Set.of("first", "second")));
  private static final EditorResult.Metadata METADATA =
      new EditorResult.Metadata(List.of(KIND), Map.of(), List.of());
  private static final EditorResult.Element ELEMENT =
      new EditorResult.Element(
          "route", "route", "a", AT, AT, AT, AT, Optional.empty(), Optional.empty());
  private static final EditorResult.SolvedBinding BINDING =
      new EditorResult.SolvedBinding(
          METADATA, List.of("a"), CONSTRAINTS, List.of(ELEMENT), List.of());

  /// A bound element with two present solved members.
  private static Site site() {
    return site("data/second");
  }

  /// Selects the path of the second member so two members can name the same solved file.
  private static Site site(String secondPath) {
    var values =
        Map.<String, Site.MemberValue>of(
            "first", new Site.MemberValue.DataFileValue("data/first"),
            "second", new Site.MemberValue.DataFileValue(secondPath));
    var element = new Site.Extension("route", AT, "a", "route", values, Map.of());
    return new Site(
        "minecraft:overworld",
        new Box(new Position(ORIGIN, ORIGIN, ORIGIN), new Position(UNIT, UNIT, UNIT)),
        List.of(),
        List.of(element),
        List.of(),
        List.of());
  }

  /// Frames one member with the chosen constraints.
  private static byte[] frame(String member, EditorResult.SiteConstraints constraints) {
    byte[] context =
        SolvedContext.of(
            new EditorResult.SolvedBinding(
                METADATA, List.of("a"), constraints, List.of(ELEMENT), List.of()),
            "route",
            member);
    return SolvedData.write(context, new byte[] {7});
  }

  @Test
  void comparesEachMemberEvenWhenItNamesAnAlreadyCheckedPath() {
    String shared = "data/first";
    var files = Map.of(shared, frame("first", CONSTRAINTS));

    var checked = Planner.solvedData(site(shared), files, BINDING, CapturedPhysics.absentWorld());

    assertEquals(Map.of("route", Cause.STALE), checked.failures());
  }

  @Test
  void solvedReadsUseTheCheckedPayloadWhileRawReadsUseTheEntireFile() {
    Site site = site();
    var extension = site.extensions().getFirst();
    byte[] first = frame("first", CONSTRAINTS);
    var files = Map.of("data/first", first, "data/second", frame("second", CONSTRAINTS));
    var checked = Planner.solvedData(site, files, BINDING, CapturedPhysics.absentWorld());
    var digests = new Digests(site.extensions(), files);
    var settings = GroupSettings.NONE.reads(extension, new SettingRefusals());
    var member = new Name("first");
    var solved =
        ElementBlock.ofRule(
            extension,
            List.of(Member.solvedDataFile(member)),
            List.of(),
            digests,
            checked.data(),
            settings,
            List.of());
    var raw =
        ElementBlock.ofRule(
            extension,
            List.of(Member.optional(member, Member.Type.DATA_FILE)),
            List.of(),
            digests,
            checked.data(),
            settings,
            List.of());

    // Invalidate the raw framing after preflight: any hidden second decode would now fail.
    first[0] = 0;
    var payload = solved.dataFile(member);
    byte[] whole = new byte[raw.dataFile(member).remaining()];
    raw.dataFile(member).get(whole);

    assertTrue(checked.failures().isEmpty());
    assertTrue(payload.isReadOnly());
    assertEquals(1, payload.remaining());
    assertEquals(7, payload.get());
    assertEquals(7, solved.dataFile(member).get());
    assertArrayEquals(first, whole);
  }

  @Test
  void validatesFramingBeforeComparingAndSelectsTheFirstMemberInNameOrder() {
    byte[] first = frame("first", CONSTRAINTS);
    byte[] second = frame("second", CONSTRAINTS);
    assertEquals(
        Map.of(),
        Planner.solvedData(
                site(),
                Map.of("data/first", first, "data/second", second),
                BINDING,
                CapturedPhysics.absentWorld())
            .failures());
    var changed =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, CHANGED_MAX_X, UNIT, UNIT), Map.of());
    byte[] stale = frame("first", changed);
    assertEquals(
        Map.of("route", Cause.STALE),
        Planner.solvedData(
                site(),
                Map.of("data/first", stale, "data/second", new byte[] {1}),
                BINDING,
                CapturedPhysics.absentWorld())
            .failures());
    assertEquals(
        Map.of("route", Cause.INVALID),
        Planner.solvedData(
                site(),
                Map.of("data/first", new byte[] {1}, "data/second", second),
                BINDING,
                CapturedPhysics.absentWorld())
            .failures());
  }
}
