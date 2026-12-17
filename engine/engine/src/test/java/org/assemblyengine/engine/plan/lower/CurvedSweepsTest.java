package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;

/// Pins how the resolver lays a sweep whose corners are rounded: its cells, the points of its
/// slots, and what an unfit path, and a path outside the bounds do.
class CurvedSweepsTest {
  private static final String COMPONENT = "fixture.curves";
  private static final Role BODY =
      new Role(new RoleName("curves:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role VERGE =
      new Role(new RoleName("curves:verge"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 7, 15));
  private static final List<Section> DECK = List.of(new Section(0, 0, Part.of(BODY, "a", STONE)));

  static Anchor at(long x, long y, long z) {
    return new Anchor.At(new Position(x, y, z));
  }

  private static Site.Extension track(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  private static Site.Extension stud(String name, String host, String slot) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        "stud",
        Map.of(
            Lowers.Parts.HOST,
            new Site.MemberValue.ElementValue(host),
            Lowers.Parts.SLOT,
            new Site.MemberValue.SlotValue(slot)),
        Map.of());
  }

  // What each element lowers to, by name: `road` gives the sweep, and each `stud` stamps stone
  // at each point of the slot.
  private static Map<String, Lowered> lower(Form.Sweep sweep, Site.Extension... studs) {
    return lower(sweep, Map.of(), studs);
  }

  // The same, where each element in `owns` composes only the roles its set lists.
  private static Map<String, Lowered> lower(
      Form.Sweep sweep, Map<String, Set<String>> owns, Site.Extension... studs) {
    return lower(List.of(sweep), owns, studs);
  }

  // The same, where `road` lowers to the forms given.
  static Map<String, Lowered> lower(
      List<Form> forms, Map<String, Set<String>> owns, Site.Extension... studs) {
    var roles = new TreeMap<String, Role>();
    roles.put(BODY.name().text(), BODY);
    roles.put(VERGE.name().text(), VERGE);
    var road =
        new Registration(
            "track",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> forms),
            roles);
    var stamp =
        new Registration(
            "stud",
            COMPONENT,
            List.of(),
            List.of(),
            List.of(),
            new Lowers.Parts(_ -> Map.of(new Position(0, 0, 0), Part.of(BODY, "s", STONE))),
            roles);

    var extensions = new TreeMap<String, Site.Extension>();
    extensions.put("road", track("road", "track"));
    for (Site.Extension each : studs) {
      extensions.put(each.name(), each);
    }

    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            List.copyOf(extensions.values()),
            List.of(),
            List.of(),
            owns);

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(road, stamp), PlanData.airChunk(), PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  static Form.Sweep curve(List<Long> radii, List<Anchor> path, Slot... slots) {
    return new Form.Sweep(path, radii, DECK, List.of(slots));
  }

  // A curved sweep whose profile has a section at each of the offsets given.
  static Form.Sweep curveAt(List<Long> radii, List<Anchor> path, long... acrosses) {
    var profile = new ArrayList<Section>();
    for (long across : acrosses) {
      profile.add(new Section(across, 0, Part.of(BODY, "a", STONE)));
    }

    return new Form.Sweep(path, radii, profile, List.of());
  }

  private static SortedMap<Position, ?> cells(Lowered lowered) {
    return assertInstanceOf(Lowered.Composed.class, lowered).cells();
  }

  // A quarter turn east to south, of radius 3, whose slot has a point every 4 cells.
  @Test
  void aCurvedSweepSetsTheCellsOfItsCurveAndItsSlotPointsFallEveryEveryCellsAlongIt() {
    var path = List.of(at(2, 0, 2), at(12, 0, 2), at(12, 0, 12));
    var posts = new Slot(new Name("posts"), 0, 1, 4);

    Map<String, Lowered> lowered =
        lower(curve(List.of(0L, 3L, 0L), path, posts), stud("post", "road", "posts"));

    // The section is on the path, so each cell of the curve is a cell of the road, and the corner
    // itself is rounded off.
    SortedMap<Position, ?> road = cells(lowered.get("road"));
    assertTrue(road.containsKey(new Position(2, 0, 2)));
    assertTrue(road.containsKey(new Position(12, 0, 12)));
    assertTrue(!road.containsKey(new Position(12, 0, 2)), "the corner is rounded off");

    // The first point is at the start, one up, and the points are the cells of indices 0, 4, 8 and
    // so on, so there are as many as the cells have fours.
    var points = new ArrayList<>(cells(lowered.get("post")).keySet());
    assertEquals(new Position(2, 1, 2), points.getFirst());
    assertEquals(Math.ceilDiv(road.size(), 4), points.size());
  }

  @Test
  void aPathThatCannotBeLaidGetsUnfitPathSetsNoCellAndLeavesItsDependentsWithADependency() {
    // The corners are at two heights.
    var path = List.of(at(2, 0, 2), at(12, 1, 2), at(12, 0, 12));

    Map<String, Lowered> lowered =
        lower(
            curve(List.of(0L, 3L, 0L), path, new Slot(new Name("posts"), 0, 0, 1)),
            stud("post", "road", "posts"));

    assertEquals(
        Set.of(Cause.UNFIT_PATH),
        assertInstanceOf(Lowered.Unresolved.class, lowered.get("road")).causes());
    assertEquals(
        Set.of(Cause.DEPENDENCY),
        assertInstanceOf(Lowered.Unresolved.class, lowered.get("post")).causes());
  }

  @Test
  void aSectionWhoseLineCannotBeLaidMakesThePathUnfitWhateverTheOtherSectionsGive() {
    // A hairpin with a section three cells to the left, on the inside of the turn.
    var path = List.of(at(5, 0, 1), at(1, 0, 8), at(8, 0, 1));
    var sections =
        List.of(
            new Section(0, 0, Part.of(BODY, "a", STONE)),
            new Section(-3, 0, Part.of(BODY, "b", STONE)));

    Map<String, Lowered> lowered =
        lower(new Form.Sweep(path, List.of(0L, 1L, 0L), sections, List.of()));

    assertEquals(
        Set.of(Cause.UNFIT_PATH),
        assertInstanceOf(Lowered.Unresolved.class, lowered.get("road")).causes());
  }

  @Test
  void aSectionTheElementDoesNotOwnStillMakesThePathUnfit() {
    // The hairpin of the test above, where only the section on the inside of the turn cannot be
    // laid, and it is under a role the element does not own.
    var path = List.of(at(5, 0, 1), at(1, 0, 8), at(8, 0, 1));
    var sections =
        List.of(
            new Section(0, 0, Part.of(BODY, "a", STONE)),
            new Section(-3, 0, Part.of(VERGE, "b", STONE)));
    var sweep = new Form.Sweep(path, List.of(0L, 1L, 0L), sections, List.of());

    Map<String, Lowered> lowered = lower(sweep, Map.of("road", Set.of(BODY.name().text())));

    assertEquals(
        Set.of(Cause.UNFIT_PATH),
        assertInstanceOf(Lowered.Unresolved.class, lowered.get("road")).causes());
  }

  @Test
  void aCurveThatReachesPastTheBoundsSetsNoCell() {
    var near = List.of(at(2, 0, 2), at(12, 0, 2), at(20, 0, 12));
    Lowered.Composed past =
        assertInstanceOf(
            Lowered.Composed.class, lower(curve(List.of(0L, 3L, 0L), near)).get("road"));
    assertTrue(past.outside());
    assertTrue(past.cells().isEmpty());
  }

  // A terminal is judged on the cells the lowerer gave, before the bounds clip them, so a sweep
  // that reaches past the bounds judges its terminals as a straight one does.
  @Test
  void aTerminalOnACurvedSweepThatReachesPastTheBoundsIsJudgedAsOnAStraightOne() {
    var path = List.of(at(2, 0, 2), at(12, 0, 2), at(20, 0, 12));
    Form terminal = new Form.Terminal(new Position(2, 0, 2), Side.WEST);

    for (List<Long> radii : List.of(List.of(0L, 0L, 0L), List.of(0L, 3L, 0L))) {
      Lowered.Composed composed =
          assertInstanceOf(
              Lowered.Composed.class,
              lower(List.<Form>of(curve(radii, path), terminal), Map.of()).get("road"));

      assertTrue(composed.outside(), "the sweep reaches past the bounds for " + radii);
      assertTrue(composed.cells().isEmpty());
    }
  }

  @Test
  void aTerminalOnACurvedSweepInsideTheBoundsSetsItsSeamAndOneOffTheSweepIsOutside() {
    var path = List.of(at(2, 0, 2), at(12, 0, 2), at(12, 0, 12));
    var sweep = curve(List.of(0L, 3L, 0L), path);

    Lowered.Composed on =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(
                    List.<Form>of(sweep, new Form.Terminal(new Position(7, 0, 2), Side.NORTH)),
                    Map.of())
                .get("road"));
    assertTrue(on.seams().contains(new Position(7, 0, 1)));

    Lowered off =
        lower(List.<Form>of(sweep, new Form.Terminal(new Position(5, 0, 5), Side.NORTH)), Map.of())
            .get("road");
    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE), assertInstanceOf(Lowered.Unresolved.class, off).causes());

    Lowered inward =
        lower(List.<Form>of(sweep, new Form.Terminal(new Position(7, 0, 2), Side.EAST)), Map.of())
            .get("road");
    assertEquals(
        Set.of(Cause.TERMINAL_INWARD), assertInstanceOf(Lowered.Unresolved.class, inward).causes());
  }

  // The curve round the corner (12,0,2) at radius 3 does not hold the corner and holds (11,0,3),
  // which the straight line through the corners does not, so a terminal is judged on the curve,
  // inside the bounds and for a sweep that reaches past them.
  @Test
  void aTerminalOnACurvedSweepIsJudgedOnTheCurveAndNotOnTheLineThroughItsCorners() {
    var radii = List.of(0L, 3L, 0L);
    var within = List.of(at(2, 0, 2), at(12, 0, 2), at(12, 0, 12));
    var past = List.of(at(2, 0, 2), at(12, 0, 2), at(12, 0, 20));
    Form corner = new Form.Terminal(new Position(12, 0, 2), Side.NORTH);
    Form arc = new Form.Terminal(new Position(11, 0, 3), Side.SOUTH);

    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE),
        assertInstanceOf(
                Lowered.Unresolved.class,
                lower(List.<Form>of(curve(radii, within), corner), Map.of()).get("road"))
            .causes());
    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE),
        assertInstanceOf(
                Lowered.Unresolved.class,
                lower(List.<Form>of(curve(radii, past), corner), Map.of()).get("road"))
            .causes());

    Lowered.Composed on =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(List.<Form>of(curve(radii, within), arc), Map.of()).get("road"));
    assertTrue(on.seams().contains(new Position(11, 0, 4)));

    Lowered.Composed beyond =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(List.<Form>of(curve(radii, past), arc), Map.of()).get("road"));
    assertTrue(beyond.outside());
    assertTrue(beyond.cells().isEmpty());
  }

  // The first leg runs east and the last runs south. The first section is on the path and the
  // second is two cells to its right and one up, so its line starts at (2,0,4) and ends at
  // (10,0,12).
  @Test
  void aCurvedSweepSetsTheSeamCellOneStepPastEachEndOfEachSection() {
    var path = List.of(at(2, 0, 2), at(12, 0, 2), at(12, 0, 12));
    var sections =
        List.of(
            new Section(0, 0, Part.of(BODY, "a", STONE)),
            new Section(2, 1, Part.of(BODY, "b", STONE)));

    Lowered.Composed composed =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(new Form.Sweep(path, List.of(0L, 3L, 0L), sections, List.of())).get("road"));

    assertEquals(
        Set.of(
            new Position(1, 0, 2),
            new Position(12, 0, 13),
            new Position(1, 1, 4),
            new Position(10, 1, 13)),
        Set.copyOf(composed.seams()));
  }

  @Test
  void aSweepWithNoRadiusAboveZeroIsLaidAsBefore() {
    var path = List.of(at(1, 0, 1), at(5, 0, 5), at(5, 0, 9));

    Lowered.Composed curved =
        assertInstanceOf(
            Lowered.Composed.class, lower(curve(List.of(0L, 0L, 0L), path)).get("road"));
    Lowered.Composed old =
        assertInstanceOf(Lowered.Composed.class, lower(new Form.Sweep(path, DECK)).get("road"));

    assertEquals(old.cells(), curved.cells());
    // The diagonal keeps cells that touch by an edge only.
    assertTrue(curved.cells().containsKey(new Position(2, 0, 2)));
    assertTrue(!curved.cells().containsKey(new Position(2, 0, 1)));
  }

  private static final List<Anchor> DIAGONAL = List.of(at(3, 0, 3), at(13, 0, 10));

  private static Form.Sweep walked(List<Anchor> path, List<Section> profile, Slot... slots) {
    return new Form.Sweep(
        path, Collections.nCopies(path.size(), 0L), Path.Laying.WALKED, profile, List.of(slots));
  }

  private static List<Path.Cell> cellsOf(List<Anchor> path, long across) {
    var corners = path.stream().map(anchor -> ((Anchor.At) anchor).position()).toList();
    return new Path(corners, Collections.nCopies(path.size(), 0L), Path.Laying.WALKED)
        .cells(across);
  }

  private static boolean touchesByAFace(Position first, Position second) {
    return Math.abs(first.x() - second.x()) + Math.abs(first.z() - second.z()) == 1;
  }

  @Test
  void aWalkedSweepOfSharpCornersSetsTheCellsOfAWidthOneDiagonalThatEachShareAFaceWithTheNext() {
    Lowered.Composed walked =
        assertInstanceOf(Lowered.Composed.class, lower(walked(DIAGONAL, DECK)).get("road"));
    Lowered.Composed segmented =
        assertInstanceOf(Lowered.Composed.class, lower(new Form.Sweep(DIAGONAL, DECK)).get("road"));

    List<Path.Cell> line = cellsOf(DIAGONAL, 0);
    assertEquals(
        line.stream().map(Path.Cell::at).collect(Collectors.toSet()),
        Set.copyOf(walked.cells().keySet()));
    for (int i = 0; i + 1 < line.size(); i++) {
      assertTrue(touchesByAFace(line.get(i).at(), line.get(i + 1).at()), "step " + i);
    }

    // The same corners segmented keep the edge-only steps and so set other cells.
    assertTrue(!walked.cells().keySet().equals(segmented.cells().keySet()));
    assertEquals(11, segmented.cells().size());
    assertEquals(18, walked.cells().size());
  }

  @Test
  void theSlotPointsOfAWalkedSweepOfSharpCornersAreItsWalkedCellsUpOne() {
    var posts = new Slot(new Name("posts"), 0, 1, 1);

    Map<String, Lowered> lowered =
        lower(walked(DIAGONAL, DECK, posts), stud("post", "road", "posts"));

    Set<Position> expected =
        cellsOf(DIAGONAL, 0).stream()
            .map(cell -> new Position(cell.at().x(), 1, cell.at().z()))
            .collect(Collectors.toSet());

    assertEquals(expected, Set.copyOf(cells(lowered.get("post")).keySet()));
  }

  // The seam cell of a terminal at each end is one step past the end cell of the section's line,
  // along the first and the last leg, and a terminal is judged on the walked cells, which the
  // segmented line of the same corners does not hold.
  @Test
  void aWalkedSweepOfSharpCornersSetsTheSeamCellsPastItsEndsAndJudgesTerminalsOnItsWalkedCells() {
    var sections =
        List.of(
            new Section(0, 0, Part.of(BODY, "a", STONE)),
            new Section(1, 1, Part.of(BODY, "b", STONE)));
    Form.Sweep sweep = walked(DIAGONAL, sections);

    Lowered.Composed laid = assertInstanceOf(Lowered.Composed.class, lower(sweep).get("road"));
    var first0 = cellsOf(DIAGONAL, 0).getFirst().at();
    var last0 = cellsOf(DIAGONAL, 0).getLast().at();
    var first1 = cellsOf(DIAGONAL, 1).getFirst().at();
    var last1 = cellsOf(DIAGONAL, 1).getLast().at();
    assertEquals(
        Set.of(
            new Position(first0.x() - 1, 0, first0.z()),
            new Position(last0.x() + 1, 0, last0.z()),
            new Position(first1.x() - 1, 1, first1.z()),
            new Position(last1.x() + 1, 1, last1.z())),
        Set.copyOf(laid.seams()));

    Lowered.Composed ends =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(
                    List.<Form>of(
                        walked(DIAGONAL, DECK),
                        new Form.Terminal(first0, Side.WEST),
                        new Form.Terminal(last0, Side.EAST)),
                    Map.of())
                .get("road"));
    assertTrue(ends.seams().contains(new Position(first0.x() - 1, 0, first0.z())));
    assertTrue(ends.seams().contains(new Position(last0.x() + 1, 0, last0.z())));

    // A cell only the walk sets: the terminal is on the walked sweep and off the segmented one.
    Set<Position> segmentedCells =
        Set.copyOf(
            assertInstanceOf(
                    Lowered.Composed.class, lower(new Form.Sweep(DIAGONAL, DECK)).get("road"))
                .cells()
                .keySet());
    Position only =
        cellsOf(DIAGONAL, 0).stream()
            .map(Path.Cell::at)
            .filter(cell -> !segmentedCells.contains(cell))
            .findFirst()
            .orElseThrow();
    Side away =
        Stream.of(Side.NORTH, Side.EAST, Side.SOUTH, Side.WEST)
            .filter(side ->
                !cellsOf(DIAGONAL, 0).stream().anyMatch(c -> c.at().equals(step(only, side))))
            .findFirst()
            .orElseThrow();

    Lowered.Composed onWalk =
        assertInstanceOf(
            Lowered.Composed.class,
            lower(List.<Form>of(walked(DIAGONAL, DECK), new Form.Terminal(only, away)), Map.of())
                .get("road"));
    assertTrue(onWalk.seams().contains(step(only, away)));

    Lowered offSegments =
        lower(
                List.<Form>of(new Form.Sweep(DIAGONAL, DECK), new Form.Terminal(only, away)),
                Map.of())
            .get("road");
    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE),
        assertInstanceOf(Lowered.Unresolved.class, offSegments).causes());
  }

  private static Position step(Position from, Side side) {
    return switch (side) {
      case EAST -> new Position(from.x() + 1, from.y(), from.z());
      case WEST -> new Position(from.x() - 1, from.y(), from.z());
      case SOUTH -> new Position(from.x(), from.y(), from.z() + 1);
      case NORTH, UP, DOWN -> new Position(from.x(), from.y(), from.z() - 1);
    };
  }

  @Test
  void aWalkedSweepOfCornersThatCannotBeLaidGetsUnfitPathWhereASegmentedOneIsLaid() {
    // Two corners at one place in a row.
    var path = List.of(at(2, 0, 2), at(6, 0, 2), at(6, 0, 2), at(6, 0, 8));
    var radii = List.of(0L, 0L, 0L, 0L);

    Lowered unfit =
        lower(new Form.Sweep(path, radii, Path.Laying.WALKED, DECK, List.of())).get("road");
    assertEquals(
        Set.of(Cause.UNFIT_PATH), assertInstanceOf(Lowered.Unresolved.class, unfit).causes());

    assertInstanceOf(
        Lowered.Composed.class,
        lower(new Form.Sweep(path, radii, Path.Laying.SEGMENTED, DECK, List.of())).get("road"));
  }
}
