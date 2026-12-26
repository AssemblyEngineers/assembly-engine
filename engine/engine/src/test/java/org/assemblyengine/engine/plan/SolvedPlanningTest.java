package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.element.SettingRefusals;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks the preflight used by planning and by editor inspection.
class SolvedPlanningTest {
  private static final int ORIGIN = 0;
  private static final int UNIT = 1;
  private static final int CHANGED_MAX_X = 2;
  private static final String FIRST = "data/first";
  private static final String SECOND = "data/second";
  private static final Place.Position AT = new Place.Position("route.ae", 1, 7);
  private static final EditorResult.Box BOUNDS = new EditorResult.Box(0, 0, 0, 1, 1, 1);
  private static final EditorResult.SiteConstraints CONSTRAINTS =
      new EditorResult.SiteConstraints(BOUNDS, Map.of());
  private static final EditorResult.Kind KIND =
      new EditorResult.Kind(
          "a",
          "route",
          Map.of("first", "DATA_FILE", "second", "DATA_FILE", "tail", "DATA_FILE"),
          List.of(),
          List.of(),
          Optional.empty(),
          Set.of("first", "second", "tail"),
          Map.of(),
          Map.of(),
          Optional.of(Set.of("first", "second", "tail")));
  private static final EditorResult.Metadata METADATA =
      new EditorResult.Metadata(List.of(KIND), Map.of(), List.of());
  private static final EditorResult.Element ELEMENT =
      new EditorResult.Element(
          "route", "route", "a", AT, AT, AT, AT, Optional.empty(), Optional.empty());
  private static final EditorResult.SolvedBinding BINDING = binding(CONSTRAINTS);
  private static final EditorResult.SolvedBinding CHANGED_BINDING =
      binding(
          new EditorResult.SiteConstraints(
              new EditorResult.Box(ORIGIN, ORIGIN, ORIGIN, CHANGED_MAX_X, UNIT, UNIT), Map.of()));

  private static EditorResult.SolvedBinding binding(EditorResult.SiteConstraints constraints) {
    return new EditorResult.SolvedBinding(
        METADATA, List.of("a"), constraints, List.of(ELEMENT), List.of());
  }

  private static Site site() {
    return site(SECOND);
  }

  /// Selects the path of the second member so two members can name the same solved file.
  private static Site site(String secondPath) {
    var values =
        Map.<String, Site.MemberValue>of(
            "first", new Site.MemberValue.DataFileValue(FIRST),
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

  private static byte[] frame(String member) {
    byte[] context = SolvedContext.of(BINDING, "route", member);
    return SolvedData.write(context, new byte[] {7});
  }

  /// A suffix can invalidate the frame after replay has already reached the observed cell.
  private static byte[] observedFrame(String member, int x, String suffix) {
    String context =
        "{\"areas\":null,\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\""
            + member
            + "\",\"protections\":[],\"world\":[[\"entity\",["
            + x
            + ",0,0],false]]}"
            + suffix;
    return SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[] {7});
  }

  /// Records replay order and distinguishes a repeated lookup from a cached file verdict.
  private static final class EntityWorld implements CapturedWorld {
    private final boolean present;
    private final List<Integer> reads = new ArrayList<>();

    private EntityWorld(boolean present) {
      this.present = present;
    }

    @Override
    public String block(int x, int y, int z) {
      throw new AssertionError("only entity presence was observed");
    }

    @Override
    public Optional<State> state(int x, int y, int z) {
      throw new AssertionError("only entity presence was observed");
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      reads.add(x);
      return Optional.of(present);
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      throw new AssertionError("only entity presence was observed");
    }
  }

  @Test
  void sharesWorldReplayButEvaluatesEachMemberAgainstTheCurrentBinding() {
    var site = site(FIRST);
    var files = Map.of(FIRST, observedFrame("first", ORIGIN, ""));
    var original = new EntityWorld(false);
    var changed = new EntityWorld(true);

    var accepted = SolvedPreflight.forEditor(site, files, BINDING, original, null);
    assertEquals(
        Map.of("first", SolveState.CURRENT, "second", SolveState.STALE, "tail", SolveState.ABSENT),
        accepted.facts().get("route"));
    assertEquals(Map.of("route", Cause.STALE), accepted.failures());
    assertEquals(List.of(ORIGIN), original.reads);

    var changedWorld = SolvedPreflight.forEditor(site, files, BINDING, changed, null);
    assertEquals(SolveState.STALE, changedWorld.facts().get("route").get("first"));
    assertTrue(changedWorld.data().solvedPayloads().isEmpty());
    assertEquals(List.of(ORIGIN), changed.reads);

    var changedBinding = SolvedPreflight.forEditor(site, files, CHANGED_BINDING, original, null);
    assertEquals(SolveState.STALE, changedBinding.facts().get("route").get("first"));
    assertTrue(changedBinding.data().solvedPayloads().isEmpty());
    assertEquals(List.of(ORIGIN, ORIGIN), original.reads);
  }

  @Test
  void cachesInvalidEnvelopesAndDoesNotMistakeThemForStaleWorldEvidence() {
    var world = new EntityWorld(true);
    var files = Map.of(FIRST, observedFrame("first", ORIGIN, " "));

    var invalid = SolvedPreflight.forEditor(site(FIRST), files, BINDING, world, null);

    assertEquals(Map.of("route", Cause.INVALID), invalid.failures());
    assertEquals(
        Map.of(
            "first", SolveState.INVALID, "second", SolveState.INVALID, "tail", SolveState.ABSENT),
        invalid.facts().get("route"));
    assertEquals(List.of(ORIGIN), world.reads);
  }

  @Test
  void solvedReadsUseTheCheckedPayloadWhileRawReadsUseTheEntireFile() {
    Site site = site();
    var extension = site.extensions().getFirst();
    byte[] first = frame("first");
    var files = Map.of(FIRST, first, SECOND, frame("second"));
    var checked =
        SolvedPreflight.forPlan(site, files, BINDING, CapturedPhysics.absentWorld(), null);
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

    // A second decode would fail, and sharing the payload's raw array would change its value.
    first[0] = 0;
    first[first.length - 1] = 0;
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
  void aPlanStopsAtTheFirstFailureWhileBothEditorPathsCheckEveryMember() {
    var files =
        Map.of(
            SECOND, observedFrame("second", UNIT, " "), FIRST, observedFrame("second", ORIGIN, ""));
    var planningWorld = new EntityWorld(false);
    var editorWorld = new EntityWorld(false);
    var sourceWorld = new EntityWorld(false);

    var planned = SolvedPreflight.forPlan(site(), files, BINDING, planningWorld, null);
    var edited = SolvedPreflight.forEditor(site(), files, BINDING, editorWorld, null);
    var sourceFacts = SolvedPreflight.editorFacts(site(), files, BINDING, sourceWorld);

    assertEquals(Map.of("route", Cause.STALE), planned.failures());
    assertEquals(planned.failures(), edited.failures());
    assertEquals(List.of(ORIGIN), planningWorld.reads);
    assertEquals(List.of(ORIGIN, UNIT), editorWorld.reads);
    assertEquals(editorWorld.reads, sourceWorld.reads);
    assertEquals(
        Map.of("first", SolveState.STALE, "second", SolveState.INVALID, "tail", SolveState.ABSENT),
        edited.facts().get("route"));
    assertEquals(edited.facts(), sourceFacts);
  }

  @Test
  void aLowererRefusalUpdatesCurrentMembersOnlyIfPreflightAllowedTheCall() {
    var world = CapturedPhysics.absentWorld();
    var site = site();
    var refused =
        List.<Lowered>of(new Lowered.Unresolved(site.extensions().getFirst(), Cause.STALE));
    var ready =
        SolvedPreflight.forEditor(
            site, Map.of(FIRST, frame("first"), SECOND, frame("second")), BINDING, world, null);
    var blocked =
        SolvedPreflight.forEditor(
            site, Map.of(FIRST, frame("second"), SECOND, frame("second")), BINDING, world, null);

    assertEquals(
        Map.of("first", SolveState.STALE, "second", SolveState.STALE, "tail", SolveState.ABSENT),
        ready.factsAfterLowering(refused).get("route"));
    assertEquals(SolveState.CURRENT, ready.facts().get("route").get("first"));
    assertEquals(
        Map.of("first", SolveState.STALE, "second", SolveState.CURRENT, "tail", SolveState.ABSENT),
        blocked.factsAfterLowering(refused).get("route"));
  }
}
