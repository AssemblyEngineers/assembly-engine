package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// Pins the holes a sweep's sections side by side fill, fixed or keyed, walked or segmented: the
/// hole under a sharp apex takes the part of the section at its offset, a terminal sees the hole as
/// a cell the sweep sets, and a section past the greatest offset a band takes refuses the sweep.
class HoleFillTest {
  private static final Role BODY =
      new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Part SIDE = Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Part MIDDLE = Part.of(BODY, "b", new BlockState("minecraft:dirt", Map.of()));
  private static final List<Section> SECTIONS =
      List.of(new Section(-1, 0, SIDE), new Section(0, 0, MIDDLE), new Section(1, 0, SIDE));

  // A walked path with a sharp apex whose three lines leave a hole under it, at the hole's offset
  // 0.
  private static final List<Position> APEX =
      List.of(new Position(2, 2, 2), new Position(8, 2, 8), new Position(14, 2, 2));
  private static final Position HOLE = new Position(8, 2, 7);

  private static List<Anchor> anchors(List<Position> corners) {
    return corners.stream().<Anchor>map(Anchor.At::new).toList();
  }

  private static List<Long> sharp(List<Position> corners) {
    return corners.stream().map(corner -> 0L).toList();
  }

  private static Form.Sweep fixed(
      List<Position> corners, Path.Laying laying, List<Section> profile) {
    return new Form.Sweep(
        anchors(corners), sharp(corners), laying, profile, List.of(), List.of(), List.of());
  }

  private static Form.Sweep fixed(List<Position> corners, Path.Laying laying) {
    return fixed(corners, laying, SECTIONS);
  }

  private static Form.Sweep keyed(List<Position> corners, Path.Laying laying, List<Section> at) {
    List<Key> keys =
        List.of(
            new Key(new Place.Fraction(new Rational(0, 1)), at),
            new Key(new Place.Fraction(new Rational(1, 1)), at));
    return new Form.Sweep(
        anchors(corners), sharp(corners), laying, List.of(), List.of(), keys, List.of());
  }

  private static Lowered lower(Form... forms) {
    return CurvedSweepsTest.lower(List.of(forms), Map.of()).get("road");
  }

  @Test
  void theHoleUnderASharpApexTakesThePartOfTheSectionAtItsOffset() {
    for (Form.Sweep sweep :
        List.of(fixed(APEX, Path.Laying.WALKED), keyed(APEX, Path.Laying.WALKED, SECTIONS))) {
      var composed = assertInstanceOf(Lowered.Composed.class, lower(sweep));

      assertFalse(composed.outside(), "the sweep reaches outside the bounds");
      assertTrue(composed.cells().containsKey(HOLE), "the hole is left for " + sweep.keys());
      assertEquals("minecraft:dirt", composed.cells().get(HOLE).block());
    }
  }

  // The hole sits under the apex, so the cell west of it is a line cell of the sweep whose east
  // face is the hole's.
  @Test
  void aTerminalFacingTheHoleFacesACellTheSweepSets() {
    var terminal = new Form.Terminal(new Position(HOLE.x() - 1, HOLE.y(), HOLE.z()), Side.EAST);
    for (Form.Sweep sweep :
        List.of(fixed(APEX, Path.Laying.WALKED), keyed(APEX, Path.Laying.WALKED, SECTIONS))) {
      var refused = assertInstanceOf(Lowered.Unresolved.class, lower(sweep, terminal));

      assertEquals(Set.of(Cause.TERMINAL_INWARD), refused.causes(), "for " + sweep.keys());
    }
  }

  // A segmented path's hole is found by the band the API gives, so the test holds for whichever
  // cells its turn leaves.
  @Test
  void aSegmentedSweepFillsItsHolesAndATerminalSeesThem() {
    var corners = List.of(new Position(4, 2, 4), new Position(10, 2, 8), new Position(7, 2, 3));
    List<Section> profile = List.of(new Section(-2, 0, SIDE), new Section(-1, 0, MIDDLE));
    var path = new Path(corners, sharp(corners), Path.Laying.SEGMENTED);
    var lines = new TreeSet<Position>();
    for (long across = -2; across <= -1; across++) {
      path.cells(across).forEach(cell -> lines.add(cell.at()));
    }
    Position hole =
        path.band(-2, -1).stream()
            .map(Path.BandCell::at)
            .filter(at -> !lines.contains(at))
            .findFirst()
            .orElseThrow();
    // A hole shares a face with a line cell, and a terminal there faces the hole.
    Map<Side, Position> beside =
        Map.of(
            Side.EAST, new Position(hole.x() - 1, hole.y(), hole.z()),
            Side.WEST, new Position(hole.x() + 1, hole.y(), hole.z()),
            Side.SOUTH, new Position(hole.x(), hole.y(), hole.z() - 1),
            Side.NORTH, new Position(hole.x(), hole.y(), hole.z() + 1));
    Side facing =
        List.of(Side.EAST, Side.WEST, Side.SOUTH, Side.NORTH).stream()
            .filter(side -> lines.contains(beside.get(side)))
            .findFirst()
            .orElseThrow();

    Form.Sweep sweep = fixed(corners, Path.Laying.SEGMENTED, profile);
    var composed = assertInstanceOf(Lowered.Composed.class, lower(sweep));
    assertTrue(composed.cells().containsKey(hole), "the hole at " + hole + " is left");

    var terminal = new Form.Terminal(beside.get(facing), facing);
    var refused = assertInstanceOf(Lowered.Unresolved.class, lower(sweep, terminal));
    assertEquals(Set.of(Cause.TERMINAL_INWARD), refused.causes());
  }

  // A column at the edge of what a `long` holds is joined to the open columns past it, so the
  // terminal beside the line faces no hole, and the look for one ends.
  @Test
  void aTerminalBesideASweepAtTheEdgeOfALongFacesNoHole() {
    long max = Long.MAX_VALUE;
    var corners = List.of(new Position(max - 10, 2, 0), new Position(max - 1, 2, 0));
    var terminal = new Form.Terminal(new Position(max - 1, 2, 1), Side.EAST);

    var refused =
        assertTimeoutPreemptively(
            Duration.ofSeconds(30),
            () ->
                assertInstanceOf(
                    Lowered.Unresolved.class,
                    lower(
                        fixed(corners, Path.Laying.SEGMENTED, List.of(SECTIONS.get(1))),
                        terminal)));

    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), refused.causes());
  }

  // The test of distance that answers a cell far from a segmented path passes over no hole: on
  // random paths of sharp turns, every hole of the band of the profile's run is near a segment.
  @Test
  void noHoleOfASegmentedSweepLiesFartherFromItsSegmentsThanTheDistanceTestAllows() {
    var random = new Random(295);
    int holes = 0;
    for (int run = 0; run < 400; run++) {
      var corners = new ArrayList<Position>();
      for (int c = 0; c < 2 + random.nextInt(4); c++) {
        corners.add(new Position(random.nextLong(-12, 13), 2, random.nextLong(-12, 13)));
      }
      long from = random.nextLong(-4, 3);
      long to = from + random.nextLong(0, 5);
      var profile = new ArrayList<Section>();
      for (long across = from; across <= to; across++) {
        profile.add(new Section(across, 0, SIDE));
      }

      var path = new Path(corners, sharp(corners), Path.Laying.SEGMENTED);
      var lines = new TreeSet<Position>();
      for (long across = from; across <= to; across++) {
        path.cells(across).forEach(cell -> lines.add(cell.at()));
      }
      for (Path.BandCell cell : path.band(from, to)) {
        holes += lines.contains(cell.at()) ? 0 : 1;
        assertTrue(
            HoleFill.nearSegment(path, profile, cell.at()),
            cell + " of " + corners + " from " + from + " to " + to);
      }
    }
    assertTrue(holes > 100, "too few holes: " + holes);
  }

  @Test
  void aKeyedSweepWithASectionPastTheBoundOfABandIsUnfitWhateverItsLaying() {
    var straight = List.of(new Position(2, 2, 2), new Position(12, 2, 2));
    for (long across : List.of((1L << 25) + 1, -(1L << 25) - 1)) {
      List<Section> past = List.of(new Section(0, 0, MIDDLE), new Section(across, 0, SIDE));
      for (Path.Laying laying : Path.Laying.values()) {
        var refused =
            assertInstanceOf(Lowered.Unresolved.class, lower(keyed(straight, laying, past)));

        assertEquals(Set.of(Cause.UNFIT_PATH), refused.causes(), laying + " at " + across);
      }
    }
  }
}
