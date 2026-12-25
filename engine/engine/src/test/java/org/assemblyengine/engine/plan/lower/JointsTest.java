package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Holds the joints of a brace's line to what they are for: a line closed through faces, which a
/// plan does not take for blocks that float, and which gives way to every other part of its sweep.
class JointsTest {
  private static final String COMPONENT = "fixture.joints";
  private static final Role CHORD = role("chord");
  private static final Role WEB = role("web");
  private static final Position ORIGIN = new Position(0, 0, 0);
  private static final Box BOUNDS = new Box(ORIGIN, new Position(15, 15, 15));
  private static final StoredSnapshot FLOOR =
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

  private static Role role(String name) {
    return new Role(new RoleName("joints:" + name), SpatialClass.BODY, Scope.UNSCOPED);
  }

  private static Part part(Role role, String tag, String block) {
    return Part.of(role, tag, new BlockState("minecraft:" + block, Map.of()));
  }

  /// Every cell within a distance of the origin along each axis.
  private static Stream<Position> around(long reach) {
    return LongStream.rangeClosed(-reach, reach)
        .boxed()
        .flatMap(x ->
            LongStream.rangeClosed(-reach, reach)
                .boxed()
                .flatMap(y ->
                    LongStream.rangeClosed(-reach, reach).mapToObj(z -> new Position(x, y, z))));
  }

  private static boolean shareAFace(Position a, Position b) {
    return Math.abs(a.x() - b.x()) + Math.abs(a.y() - b.y()) + Math.abs(a.z() - b.z()) == 1;
  }

  // The line and its joints, followed from the lower end, step through a face each time.
  @Test
  void theJointsCloseEveryLineBelowItsHigherCells() {
    around(4)
        .filter(to -> !to.equals(ORIGIN))
        .forEach(to -> {
          Joints joints = Joints.of(ORIGIN, to);
          List<Position> line = CellGeometry.segment(joints.low(), joints.high());
          var closing = new ArrayList<>(joints.cells());
          Position at = line.getFirst();
          for (Position next : line.subList(1, line.size())) {
            while (!shareAFace(at, next)) {
              Position joint = closing.removeFirst();
              assertTrue(shareAFace(at, joint), "a joint of the line to " + to + " after " + at);
              assertEquals(at.y(), joint.y(), "a joint is as low as the cell it follows");
              at = joint;
            }
            at = next;
          }
          assertEquals(List.of(), closing, "the line to " + to + " has no joint it does not need");
        });
  }

  @Test
  void aCellIsHeldExactlyWhenItIsAJoint() {
    around(3)
        .forEach(to -> {
          Joints joints = Joints.of(ORIGIN, to);
          Set<Position> cells = new HashSet<>(joints.cells());
          assertEquals(cells.isEmpty(), joints.none(), "to " + to);
          around(4)
              .forEach(cell ->
                  assertEquals(
                      cells.contains(cell), joints.hold(cell), "to " + to + " at " + cell));
        });
  }

  // The two ends are further apart than a `long` holds, and the walk is worked out for the one
  // cell.
  @Test
  void aJointIsFoundOnALineAcrossEveryCoordinate() {
    var low = new Position(Long.MIN_VALUE, Long.MIN_VALUE, 0);
    var high = new Position(Long.MAX_VALUE, Long.MAX_VALUE, 0);
    Joints joints = Joints.of(high, low);

    assertTrue(joints.hold(new Position(1, 0, 0)));
    assertFalse(joints.hold(ORIGIN), "a cell of the line");
    assertFalse(joints.hold(new Position(0, 1, 0)), "a cell above the line");
    assertFalse(joints.hold(low));
    assertFalse(joints.hold(high));
  }

  /// A truss between a chord on the ground and one 5 above it, of lines at 45 degrees and of lines
  /// at a steep slope.
  private static Form.Sweep truss(boolean curved) {
    var web = new Brace.Parts(part(WEB, "web", "dirt"));
    var low = new Brace.End(new Name("low"));
    var high = new Brace.End(new Name("high"));
    List<Anchor> path =
        Stream.of(new Position(1, 1, 1), new Position(13, 1, 1), new Position(13, 1, 13))
            .limit(curved ? 3 : 2)
            .<Anchor>map(Anchor.At::new)
            .toList();
    return new Form.Sweep(
        path,
        curved ? List.of(0L, 6L, 0L) : List.of(0L, 0L),
        curved ? Path.Laying.WALKED : Path.Laying.SEGMENTED,
        List.of(chord(0, "low"), chord(5, "high")),
        List.of(),
        List.of(),
        List.of(
            new Brace(low, high, 5, 10, 0, web),
            new Brace(high, low, 5, 10, 5, web),
            new Brace(low, high, 2, 10, 2, web)));
  }

  /// The truss with joints of one block on each of its lines.
  private static Form.Sweep joined(Form.Sweep truss, String block) {
    var joints = Optional.of(new Brace.Parts(part(WEB, "web", block)));
    return new Form.Sweep(
        truss.path(),
        truss.radii(),
        truss.laying(),
        truss.profile(),
        truss.slots(),
        truss.keys(),
        truss.braces().stream()
            .map(brace ->
                new Brace(
                    brace.from(),
                    brace.to(),
                    brace.step(),
                    brace.every(),
                    brace.start(),
                    brace.parts(),
                    joints))
            .toList());
  }

  private static Section chord(long up, String name) {
    return new Section(0, up, up, part(CHORD, "chord", "stone"), Optional.of(new Name(name)));
  }

  private static Site site(Map<String, Set<String>> owns) {
    var element =
        new Site.Extension(
            "truss", new Place.Position("truss.ae", 1, 7), COMPONENT, "truss", Map.of(), Map.of());
    return new Site(
        "minecraft:overworld", BOUNDS, List.of(), List.of(element), List.of(), List.of(), owns);
  }

  private static List<Lowered> lower(Site site, Form... forms) {
    var roles = new TreeMap<String, Role>();
    Stream.of(CHORD, WEB).forEach(role -> roles.put(role.name().text(), role));
    var kind =
        new Registration(
            "truss",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of(forms)),
            roles);
    return Lowering.lower(
        List.of(kind),
        new Lowering.Inputs(site, FLOOR, PlanData.registry(), Map.of(), Map.of(), Map.of()));
  }

  private static SortedMap<Position, Lowered.SetCell> cells(
      Form.Sweep sweep, Map<String, Set<String>> owns) {
    return assertInstanceOf(Lowered.Composed.class, lower(site(owns), sweep).getFirst()).cells();
  }

  private static List<String> findings(Form.Sweep sweep) {
    Site site = site(Map.of());
    return CellPlanner.plan(
            new CellPlanner.SiteInput(site, lower(site, sweep), Set.of()),
            new CellPlanner.Stored(FLOOR, PlanData.registry()),
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, Rules.NONE, Reports.NONE))
        .findings()
        .stream()
        .map(finding -> finding.code().text())
        .distinct()
        .toList();
  }

  // The lines hang between their ends, so without joints a plan reports their inner cells as
  // floating. With joints it has nothing to say, on a straight path and on a curve.
  @Test
  void aTrussFloatsWithoutJointsAndStandsWithThem() {
    for (boolean curved : new boolean[] {false, true}) {
      assertEquals(List.of("AE4091"), findings(truss(curved)));
      assertEquals(List.of(), findings(joined(truss(curved), "dirt")));
    }
  }

  // A section that clears the space between the chords gives way to the lines, and has to give way
  // to their joints too, since air holds nothing up.
  @Test
  void aTrussWhosePanelsAreClearedStandsToo() {
    for (boolean curved : new boolean[] {false, true}) {
      Form.Sweep truss = joined(truss(curved), "dirt");
      var sections = new ArrayList<>(truss.profile());
      sections.add(new Section(0, 1, 4, part(CHORD, "air", "air"), Optional.empty()));
      var cleared =
          new Form.Sweep(
              truss.path(),
              truss.radii(),
              truss.laying(),
              sections,
              truss.slots(),
              truss.keys(),
              truss.braces());
      assertEquals(List.of(), findings(cleared));
    }
  }

  // The site leaves the line out and keeps its joints. An upright line has none, so it is not
  // outside where it leaves the site. A slanted one is, and is not listed to find that out.
  @Test
  void onlyALineWithJointsPutsThemOutside() {
    var owns = Map.of("truss", Set.of(CHORD.name().text()));
    var bands = new Brace.Parts(part(CHORD, "joint", "dirt"));
    var foot = new Brace.End(new Name("low"), 0, 1);
    long far = 1_000_000_000_000L;

    for (long step : new long[] {0, 2}) {
      var brace =
          new Brace(
              foot,
              new Brace.End(new Name("low"), 0, far),
              step,
              100,
              0,
              new Brace.Parts(part(WEB, "web", "dirt")),
              Optional.of(bands));
      var sweep =
          new Form.Sweep(
              List.of(new Anchor.At(new Position(1, 1, 1)), new Anchor.At(new Position(9, 1, 1))),
              List.of(0L, 0L),
              Path.Laying.SEGMENTED,
              List.of(chord(0, "low")),
              List.of(),
              List.of(),
              List.of(brace));
      var composed = assertInstanceOf(Lowered.Composed.class, lower(site(owns), sweep).getFirst());
      assertEquals(step != 0, composed.outside(), "a line of " + step + " stations");
      assertEquals(step != 0 ? 0 : 9, composed.cells().size());
    }
  }

  // The first line runs from (1, 1, 1) to (6, 6, 1), so (5, 4, 1) is a joint of it and on no line.
  @Test
  void anElementCanEndAtAJoint() {
    var joint = new Position(5, 4, 1);
    var terminal = new Form.Terminal(joint, Side.NORTH);
    Site site = site(Map.of());

    Lowered with = lower(site, joined(truss(false), "dirt"), terminal).getFirst();
    assertEquals(
        Set.of(new Position(5, 4, 0)),
        assertInstanceOf(Lowered.Composed.class, with).seams().stream()
            .filter(seam -> seam.y() == joint.y())
            .collect(Collectors.toSet()));

    Lowered without = lower(site, truss(false), terminal).getFirst();
    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE),
        assertInstanceOf(Lowered.Unresolved.class, without).causes());
  }

  // The checks of roles and payloads read the parts of a sweep here, so a part of the joints that
  // is
  // missing would go into a plan unchecked.
  @Test
  void thePartsOfASweepIncludeThoseOfEachBandOfItsJoints() {
    var bands =
        Stream.of("flat", "gentle", "diagonal", "steep")
            .map(band -> part(WEB, band, "dirt"))
            .toList();
    var brace = truss(false).braces().getFirst();
    var joints = new Brace.Parts(bands.get(0), bands.get(1), bands.get(2), bands.get(3));
    var joined = new Brace(brace.from(), brace.to(), 5, 10, 0, brace.parts(), Optional.of(joints));
    var sweep =
        new Form.Sweep(
            List.of(new Anchor.At(ORIGIN), new Anchor.At(new Position(9, 0, 0))),
            List.of(0L, 0L),
            Path.Laying.SEGMENTED,
            List.of(chord(0, "low"), chord(5, "high")),
            List.of(),
            List.of(),
            List.of(joined));

    assertTrue(LoweringChecks.parts(sweep).containsAll(bands));
  }

  // A chord that the site leaves out keeps no joint away, and joints that it leaves out are not
  // laid. The tag of the joints ranks above the chord's, which does not let them take its cells.
  @Test
  void onlyPartsThatTheElementOwnsKeepAJointAway() {
    var foot = new Position(2, 1, 1);
    Form.Sweep sweep = joined(truss(false), "grass_block");

    assertEquals("minecraft:stone", cells(sweep, Map.of()).get(foot).block());
    var web = Map.of("truss", Set.of(WEB.name().text()));
    assertEquals("minecraft:grass_block", cells(sweep, web).get(foot).block());
    var chord = Map.of("truss", Set.of(CHORD.name().text()));
    assertTrue(
        cells(sweep, chord).values().stream()
            .allMatch(cell -> cell.block().equals("minecraft:stone")));
  }
}
