package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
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
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins the clauses of the seam terminals that the fixtures' model cannot state: the forms it
/// leaves out (a stamp, columns, a clear and a removal), parts of real roles under an `owns` block,
/// the causes an element gets before a terminal is judged, the elements a plan holds out, and a
/// cell another element wins.
class SeamTerminalsPlanTest {
  private static final String COMPONENT = "fixture.seams";
  private static final Role BODY =
      new Role(new RoleName("seams:body"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final Role EDGE =
      new Role(new RoleName("seams:edge"), SpatialClass.EDGE, Scope.UNSCOPED);
  private static final Role SHELL =
      new Role(new RoleName("seams:shell"), SpatialClass.ENVELOPE, Scope.UNSCOPED);
  private static final Part STONE_BODY =
      Part.of(BODY, "a", new BlockState("minecraft:stone", Map.of()));
  private static final Part DIRT_EDGE =
      Part.of(EDGE, "a", new BlockState("minecraft:dirt", Map.of()));
  private static final Part DIRT_SHELL =
      Part.of(SHELL, "a", new BlockState("minecraft:dirt", Map.of()));
  private static final Set<String> EDGE_ONLY = Set.of(EDGE.name().text());
  private static final Set<String> BODY_ONLY = Set.of(BODY.name().text());

  /// One chunk, 16 layers from y 0.
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(15, 15, 15));

  /// A snapshot whose chunk is stone in layers 0 and 1 and air above.
  private static final StoredSnapshot SNAPSHOT =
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
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14)))));

  private static Registration kind(String name, Lowerer lowerer) {
    var roles = new TreeMap<String, Role>();
    for (Role role : List.of(BODY, EDGE, SHELL)) {
      roles.put(role.name().text(), role);
    }

    return new Registration(
        name, COMPONENT, List.of(), List.of(), List.of(), new Lowers.Forms(lowerer), roles);
  }

  private static Site.Extension element(String name, String kind) {
    return new Site.Extension(
        name, new Place.Position(name + ".ae", 1, 7), COMPONENT, kind, Map.of(), Map.of());
  }

  // What each element lowers to, by name, where each element is of the kind `deck` and gives the
  // forms of its entry, and where the `owns` block of an element lists the roles it has an entry
  // for.
  private static Map<String, Lowered> lower(
      Map<String, Set<String>> owns, Map<String, List<Form>> forms) {
    var elements = new ArrayList<Site.Extension>();
    forms.keySet().stream().sorted().forEach(name -> elements.add(element(name, "deck")));

    return lower(owns, elements, kind("deck", e -> forms.get(e.name().text())));
  }

  private static Map<String, Lowered> lower(
      Map<String, Set<String>> owns, List<Site.Extension> elements, Registration... kinds) {
    return lower(BOUNDS, owns, elements, kinds);
  }

  private static Map<String, Lowered> lower(
      Box bounds,
      Map<String, Set<String>> owns,
      List<Site.Extension> elements,
      Registration... kinds) {
    var site =
        new Site("minecraft:overworld", bounds, List.of(), elements, List.of(), List.of(), owns);

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered element :
        TestLowering.lower(site, List.of(kinds), SNAPSHOT, PlanData.registry())) {
      lowered.put(element.element().name(), element);
    }

    return lowered;
  }

  // What the one element `deck` lowers to, under an `owns` block that lists the roles given, or
  // none.
  private static Lowered deck(Set<String> owns, Form... forms) {
    Map<String, Set<String>> block = owns == null ? Map.of() : Map.of("deck", owns);

    return lower(block, Map.of("deck", List.of(forms))).get("deck");
  }

  // What the one element `deck` lowers to in bounds other than the usual, with no `owns` block.
  private static Lowered deckIn(Box bounds, Form... forms) {
    var deck = List.of(element("deck", "deck"));

    return lower(bounds, Map.of(), deck, kind("deck", e -> List.of(forms))).get("deck");
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  private static Set<Position> cellsOf(Lowered lowered) {
    var cells = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    cells.addAll(assertInstanceOf(Lowered.Composed.class, lowered).cells().keySet());

    return cells;
  }

  private static Set<Position> seams(Lowered lowered) {
    var seams = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    seams.addAll(assertInstanceOf(Lowered.Composed.class, lowered).seams());

    return seams;
  }

  private static Set<Position> cells(Position... cells) {
    var sorted = new TreeSet<Position>(Coordinates.BOTTOM_UP);
    sorted.addAll(List.of(cells));

    return sorted;
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  private static Anchor anchor(long x, long y, long z) {
    return new Anchor.At(at(x, y, z));
  }

  private static Box box(long x0, long y0, long z0, long x1, long y1, long z1) {
    return new Box(at(x0, y0, z0), at(x1, y1, z1));
  }

  /// A form that sets two cells, a terminal at the second facing out of them, one at the first
  /// facing the second, and a cell no form sets.
  private record Shape(Form form, Position last, Position first, Position away, Position seam) {}

  // The terminals on a form's cells and off them, and the seam an `owns` block that lists no role
  // of its parts leaves.
  private static void judge(Shape shape, boolean dropped) {
    var out = new Form.Terminal(shape.last(), Side.EAST);
    var in = new Form.Terminal(shape.first(), Side.EAST);
    var off = new Form.Terminal(shape.away(), Side.EAST);

    assertEquals(cells(shape.seam()), seams(deck(null, shape.form(), out)));
    assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(deck(null, shape.form(), in)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, shape.form(), off)));

    // The block lists a role no part has: a clear and a removal are never dropped, so their
    // terminals keep the seam, and the parts of the other forms are, so theirs lose it.
    Set<Position> kept = dropped ? Set.of() : cells(shape.seam());
    assertEquals(kept, seams(deck(EDGE_ONLY, shape.form(), out)));
    assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(deck(EDGE_ONLY, shape.form(), in)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(EDGE_ONLY, shape.form(), off)));
  }

  @Test
  void aStampGivesTheCellsAnOffsetLandsOnToItsTerminals() {
    var stamp =
        new Form.Stamp(
            anchor(4, 1, 4), 0, Map.of(at(0, 0, 0), STONE_BODY, at(1, 0, 0), STONE_BODY));

    judge(new Shape(stamp, at(5, 1, 4), at(4, 1, 4), at(9, 1, 4), at(6, 1, 4)), true);
  }

  @Test
  void aStampTurnedByAQuarterTurnPutsItsCellsWhereItTurnsThem() {
    // A quarter turn takes the offset (1, 0, 0) to (0, 0, 1).
    var stamp =
        new Form.Stamp(
            anchor(4, 1, 4), 1, Map.of(at(0, 0, 0), STONE_BODY, at(1, 0, 0), STONE_BODY));
    var terminal = new Form.Terminal(at(4, 1, 5), Side.SOUTH);

    assertEquals(cells(at(4, 1, 6)), seams(deck(null, stamp, terminal)));
    assertEquals(
        Set.of(Cause.TERMINAL_OUTSIDE),
        causes(deck(null, stamp, new Form.Terminal(at(5, 1, 4), Side.EAST))));
  }

  @Test
  void aColumnsGivesTheCellsItFillsDownToTheGroundToItsTerminals() {
    var columns = new Form.Columns(box(4, 2, 4, 5, 3, 4), STONE_BODY, List.of());

    judge(new Shape(columns, at(5, 3, 4), at(4, 3, 4), at(9, 3, 4), at(6, 3, 4)), true);
  }

  @Test
  void aColumnsDoesNotSetTheGroundItStopsAt() {
    var columns = new Form.Columns(box(4, 2, 4, 4, 6, 4), STONE_BODY, List.of());
    // Layer 1 is stone, the ground, so the lowest cell the columns fill is at y 2.
    var ground = new Form.Terminal(at(4, 1, 4), Side.EAST);
    var lowest = new Form.Terminal(at(4, 2, 4), Side.EAST);

    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, columns, ground)));
    assertEquals(cells(at(5, 2, 4)), seams(deck(null, columns, lowest)));
  }

  @Test
  void aClearGivesItsCellsToItsTerminalsAndNoOwnsBlockDropsThem() {
    var clear = new Form.Clear(box(4, 2, 4, 5, 2, 4));

    judge(new Shape(clear, at(5, 2, 4), at(4, 2, 4), at(9, 2, 4), at(6, 2, 4)), false);
  }

  @Test
  void aRemovalGivesTheCellsItClearsToItsTerminalsAndNoOwnsBlockDropsThem() {
    // Layer 1 is stone, so the removal of stone clears both cells.
    var removal = new Form.Removal(box(4, 1, 4, 5, 1, 4), List.of("minecraft:stone"));

    judge(new Shape(removal, at(5, 1, 4), at(4, 1, 4), at(9, 1, 4), at(6, 1, 4)), false);
  }

  @Test
  void aRemovalClearsNothingOutOfItsBlocksSoATerminalOnThoseCellsIsOutside() {
    // Layer 2 is air, which the removal does not list, so it sets no cell there.
    var removal = new Form.Removal(box(4, 2, 4, 5, 2, 4), List.of("minecraft:stone"));
    var terminal = new Form.Terminal(at(5, 2, 4), Side.EAST);

    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, removal, terminal)));
  }

  @Test
  void aDropKeepsTheSeamOfAKeptPartOfAStampAndLosesThatOfADroppedOne() {
    var stamp =
        new Form.Stamp(anchor(4, 1, 4), 0, Map.of(at(0, 0, 0), STONE_BODY, at(1, 0, 0), DIRT_EDGE));
    var body = new Form.Terminal(at(4, 1, 4), Side.WEST);
    var edge = new Form.Terminal(at(5, 1, 4), Side.EAST);

    assertEquals(cells(at(3, 1, 4), at(6, 1, 4)), seams(deck(null, stamp, body, edge)));
    // The body part is dropped, so its terminal gives no seam, and the edge part is kept.
    assertEquals(cells(at(6, 1, 4)), seams(deck(EDGE_ONLY, stamp, body, edge)));
    assertEquals(cells(at(3, 1, 4)), seams(deck(BODY_ONLY, stamp, body, edge)));
  }

  @Test
  void aDropJudgesATerminalByTheCellsTheFormsSetBeforeIt() {
    var stamp =
        new Form.Stamp(anchor(4, 1, 4), 0, Map.of(at(0, 0, 0), STONE_BODY, at(1, 0, 0), DIRT_EDGE));
    // The seam cell is the body part's cell, which the block drops, and it is still inward.
    var inward = new Form.Terminal(at(5, 1, 4), Side.WEST);

    assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(deck(EDGE_ONLY, stamp, inward)));
  }

  @Test
  void aDropKeepsTheSeamOfAKeptCellOfACellsFormAndLosesThatOfADroppedOne() {
    var cells = new Form.Cells(Map.of(at(4, 3, 4), STONE_BODY, at(5, 3, 4), DIRT_EDGE));
    var body = new Form.Terminal(at(4, 3, 4), Side.WEST);
    var edge = new Form.Terminal(at(5, 3, 4), Side.EAST);

    assertEquals(cells(at(3, 3, 4)), seams(deck(BODY_ONLY, cells, body, edge)));
    assertEquals(cells(at(6, 3, 4)), seams(deck(EDGE_ONLY, cells, body, edge)));
  }

  @Test
  void aDropLeavesAColumnsTerminalWithNoSeamWhileAnotherFormKeepsACell() {
    var columns = new Form.Columns(box(4, 2, 4, 4, 3, 4), STONE_BODY, List.of());
    var solid = new Form.Solid(box(9, 5, 9, 9, 5, 9), DIRT_EDGE);
    var up = new Form.Terminal(at(4, 3, 4), Side.UP);

    Lowered owned = deck(EDGE_ONLY, columns, solid, up);

    // The columns are dropped whole, and the element keeps the solid's cell.
    assertEquals(cells(), seams(owned));
    assertEquals(1, assertInstanceOf(Lowered.Composed.class, owned).cells().size());
  }

  @Test
  void aTerminalAtACellAnotherElementWinsKeepsItsSeamAndIsNotOutside() {
    // The deck's envelope loses the cell at x 3 to the cover's body, and still sets it.
    var deck = new Form.Solid(box(2, 1, 0, 3, 1, 0), DIRT_SHELL);
    var terminal = new Form.Terminal(at(3, 1, 0), Side.EAST);
    var cover = new Form.Solid(box(3, 1, 0, 3, 1, 0), STONE_BODY);

    Map<String, Lowered> lowered =
        lower(Map.of(), Map.of("cover", List.of(cover), "deck", List.of(deck, terminal)));

    assertEquals(cells(at(4, 1, 0)), seams(lowered.get("deck")));
    assertEquals(2, assertInstanceOf(Lowered.Composed.class, lowered.get("deck")).cells().size());

    CellPlanner.Planned planned = plan(lowered, seam(List.of("post")));
    assertEquals(List.of("open_seam deck"), found(planned, Code.PHYSICAL_SEAM));
    // The cover is of the same kind and gives no seam, so it alone gets the finding of a missing
    // seam.
    assertEquals(List.of("no_seam cover"), found(planned, Code.PHYSICAL_MISSING_SEAM));
    assertEquals(List.of(), found(planned, Code.LOWERING));
  }

  @Test
  void anElementThatGetsAnEarlierCauseKeepsItAlone() {
    var outside = new Form.Terminal(at(9, 1, 9), Side.EAST);
    Role foreign = new Role(new RoleName("other:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var wrongRole =
        new Form.Solid(
            box(1, 1, 1, 1, 1, 1),
            Part.of(foreign, "a", new BlockState("minecraft:stone", Map.of())));
    var lonely =
        new Form.Stamp(
            new Anchor.Named(new Name("nobody"), new Name("top")),
            0,
            Map.of(at(0, 0, 0), STONE_BODY));

    // A part of a role the component did not register, and a name no element publishes.
    assertEquals(Set.of(Cause.FOREIGN_ROLE), causes(deck(null, wrongRole, outside)));
    assertEquals(Set.of(Cause.UNKNOWN_ANCHOR), causes(deck(null, lonely, outside)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, outside)));
  }

  @Test
  void theFirstTerminalThatBreaksARuleNamesTheCauseAndOutsideComesBeforeInward() {
    var solid = new Form.Solid(box(4, 1, 4, 5, 1, 4), STONE_BODY);
    var inward = new Form.Terminal(at(4, 1, 4), Side.EAST);
    var outside = new Form.Terminal(at(9, 1, 9), Side.EAST);
    // Beside the cells and facing one of them.
    var both = new Form.Terminal(at(6, 1, 4), Side.WEST);

    assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(deck(null, solid, inward, outside)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, solid, outside, inward)));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, solid, both)));
  }

  @Test
  void anElementThatDependsOnAnInvalidTerminalGetsDependency() {
    var bad =
        List.<Form>of(
            new Form.Solid(box(1, 1, 1, 1, 1, 1), STONE_BODY),
            new Form.Mark(new Name("end"), anchor(1, 1, 1)),
            new Form.Terminal(at(9, 1, 9), Side.EAST));
    var span =
        List.<Form>of(
            new Form.Stamp(
                new Anchor.Named(new Name("bad"), new Name("end")),
                0,
                Map.of(at(0, 0, 0), STONE_BODY)));

    Map<String, Lowered> lowered = lower(Map.of(), Map.of("bad", bad, "span", span));

    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(lowered.get("bad")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("span")));
  }

  @Test
  void aNeighborOfAnInvalidTerminalReadsTheCellsItSetsAndFailsForThem() {
    var solid = new Form.Solid(box(4, 5, 4, 5, 5, 4), STONE_BODY);
    var outside = List.<Form>of(solid, new Form.Terminal(at(9, 9, 9), Side.EAST));
    var inward = List.<Form>of(solid, new Form.Terminal(at(4, 5, 4), Side.EAST));
    var reader =
        List.<Form>of(
            new Form.Stamp(
                new Anchor.GroundBelow(anchor(4, 8, 4), List.of()),
                0,
                Map.of(at(0, 1, 0), STONE_BODY)));

    Map<String, Lowered> valid = lower(Map.of(), Map.of("bad", List.of(solid), "reader", reader));
    // The stone `bad` sets at y 5 is the ground `reader` finds, so it stands at y 6, not at y 2
    // above the stone of the world.
    assertEquals(cells(at(4, 6, 4)), cellsOf(valid.get("reader")));

    // `bad` is settled whatever finding it gets afterward, so `reader` depends on it and fails for
    // it. Were `bad` no candidate, `reader` would not depend on it and would get unseen ground, and
    // were it not settled, `reader` would be planned at y 2 with no finding.
    Map<String, Lowered> far = lower(Map.of(), Map.of("bad", outside, "reader", reader));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(far.get("bad")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(far.get("reader")));

    Map<String, Lowered> in = lower(Map.of(), Map.of("bad", inward, "reader", reader));
    assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(in.get("bad")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(in.get("reader")));
  }

  @Test
  void theCellsOfAnInvalidTerminalElementAreUnseenGroundForAnElementThatDoesNotDependOnIt() {
    // `a` removes the stone at y 1 of two columns. `reader`'s read, in the second, stops at that
    // stone, so it depends on `a` and not on `bad`, whose stamp stands on the ground of the first
    // and so sets a cell of the second at y 1 once it is resolved. `reader`'s resolution then
    // passes that cell, which is ground for `bad` and not for it.
    var a = List.<Form>of(new Form.Removal(box(0, 1, 0, 1, 1, 0), List.of("minecraft:stone")));
    var stamp =
        new Form.Stamp(
            new Anchor.GroundBelow(anchor(0, 9, 0), List.of()), 0, Map.of(at(1, 1, 0), STONE_BODY));
    var reader =
        List.<Form>of(
            new Form.Stamp(
                new Anchor.GroundBelow(anchor(1, 2, 0), List.of()),
                0,
                Map.of(at(0, 2, 0), STONE_BODY)));

    Map<String, Lowered> valid =
        lower(Map.of(), Map.of("a", a, "bad", List.of(stamp), "reader", reader));
    Map<String, Lowered> lowered =
        lower(
            Map.of(),
            Map.of(
                "a",
                a,
                "bad",
                List.of(stamp, new Form.Terminal(at(9, 9, 9), Side.EAST)),
                "reader",
                reader));

    assertEquals(cells(at(1, 1, 0)), cellsOf(valid.get("bad")));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(valid.get("reader")));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(lowered.get("bad")));
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("reader")));
  }

  // Three elements: `c` has a ground read that `a` and `b` change, so `c` has unseen ground.
  private static Map<String, List<Form>> unseenGround(Form... withC) {
    var c = new ArrayList<Form>();
    c.add(new Form.Mark(new Name("m"), new Anchor.GroundBelow(anchor(0, 9, 0), List.of())));
    c.addAll(List.of(withC));

    // `c`'s candidate read stops at the stone at y 1, which `a` removes, so `c` depends on `a`, and
    // its read then takes the stone at y 0, which `b` clears.
    return Map.of(
        "a", List.of(new Form.Removal(box(0, 1, 0, 0, 1, 0), List.of("minecraft:stone"))),
        "b", List.of(new Form.Clear(box(0, 0, 0, 0, 0, 0))),
        "c", c);
  }

  @Test
  void anInvalidTerminalIsTheOnlyCauseOfAnElementWhoseReadHasUnseenGround() {
    var outside = new Form.Terminal(at(9, 9, 9), Side.EAST);

    Map<String, Lowered> control = lower(Map.of(), unseenGround());
    Map<String, Lowered> lowered = lower(Map.of(), unseenGround(outside));

    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(control.get("c")));
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(lowered.get("c")));
    assertEquals(cells(at(0, 1, 0)), cellsOf(lowered.get("a")));
  }

  @Test
  void aDependencyThatFailsAfterwardsTakesTheCauseOfAnInvalidTerminal() {
    var forms = new TreeMap<>(unseenGround());
    forms.put(
        "t",
        List.of(
            new Form.Stamp(
                new Anchor.Named(new Name("c"), new Name("m")), 0, Map.of(at(0, 0, 0), STONE_BODY)),
            new Form.Terminal(at(9, 9, 9), Side.EAST)));

    Map<String, Lowered> lowered = lower(Map.of(), forms);

    // `c` has unseen ground once every element is settled, and `t` is settled with an invalid
    // terminal, which the finding of the element it depends on outranks.
    assertEquals(Set.of(Cause.UNSEEN_GROUND), causes(lowered.get("c")));
    assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get("t")));
  }

  @Test
  void aColumnsReachingPastTheSnapshotIsJudgedAsASolidOfTheSameBoxIs() {
    // The bounds and the snapshot end at x 15, and the columns reach x 17.
    var columns = new Form.Columns(box(14, 5, 4, 17, 5, 4), STONE_BODY, List.of());
    var solid = new Form.Solid(box(14, 5, 4, 17, 5, 4), STONE_BODY);
    var far = new Form.Terminal(at(17, 5, 4), Side.EAST);
    var near = new Form.Terminal(at(14, 5, 4), Side.WEST);
    var inward = new Form.Terminal(at(16, 5, 4), Side.WEST);
    var beyond = new Form.Terminal(at(18, 5, 4), Side.EAST);

    // Both reach out of the bounds, so neither sets a cell there and the element is held out by the
    // plan, while a terminal on a cell of the box is valid for each and one off the box is not.
    for (Form form : List.of(columns, solid)) {
      String shape = form.getClass().getSimpleName();
      assertEquals(Set.of(Cause.TERMINAL_INWARD), causes(deck(null, form, inward)), shape);
      assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deck(null, form, beyond)), shape);
      assertTrue(assertInstanceOf(Lowered.Composed.class, deck(null, form, far)).outside(), shape);
      assertTrue(assertInstanceOf(Lowered.Composed.class, deck(null, form, near)).outside(), shape);
    }
  }

  @Test
  void aColumnsIsJudgedByTheSnapshotInsideTheBoundsAlone() {
    // The bounds end at x 7, and the snapshot reaches x 15 with stone in layers 0 and 1.
    Box bounds = box(0, 0, 0, 7, 15, 7);
    var columns = new Form.Columns(box(6, 0, 4, 9, 3, 4), STONE_BODY, List.of());
    // The stone beyond the bounds is not read, so the column at x 9 is filled to its bottom.
    var beyond = new Form.Terminal(at(9, 1, 4), Side.EAST);
    // The stone inside them is the ground the column at x 6 stops at, and the cell is not filled.
    var ground = new Form.Terminal(at(6, 1, 4), Side.WEST);
    var filled = new Form.Terminal(at(6, 2, 4), Side.WEST);

    assertTrue(assertInstanceOf(Lowered.Composed.class, deckIn(bounds, columns, beyond)).outside());
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deckIn(bounds, columns, ground)));
    assertTrue(assertInstanceOf(Lowered.Composed.class, deckIn(bounds, columns, filled)).outside());
  }

  @Test
  void aRemovalIsJudgedByTheSnapshotInsideTheBoundsAlone() {
    // The bounds end at x 7, and the snapshot reaches x 15 with stone in layers 0 and 1.
    Box bounds = box(0, 0, 0, 7, 15, 7);
    var removal = new Form.Removal(box(6, 1, 4, 9, 2, 4), List.of("minecraft:air"));
    // The stone beyond the bounds is not read, so the cell at x 9 counts as cleared.
    var beyond = new Form.Terminal(at(9, 1, 4), Side.EAST);
    // The stone inside them is not in the removal's list, so the cell at x 6 is not cleared.
    var stone = new Form.Terminal(at(6, 1, 4), Side.WEST);
    var cleared = new Form.Terminal(at(6, 2, 4), Side.WEST);

    assertTrue(assertInstanceOf(Lowered.Composed.class, deckIn(bounds, removal, beyond)).outside());
    assertEquals(Set.of(Cause.TERMINAL_OUTSIDE), causes(deckIn(bounds, removal, stone)));
    assertTrue(
        assertInstanceOf(Lowered.Composed.class, deckIn(bounds, removal, cleared)).outside());
  }

  @Test
  void anElementHeldOutByAnotherFindingGetsNeitherSeamFinding() {
    // `span` depends on an invalid element, and `left` and `right` conflict over a cell. Each is of
    // a kind with a seam condition and has no seam.
    var bad =
        List.<Form>of(
            new Form.Mark(new Name("end"), anchor(1, 1, 1)),
            new Form.Terminal(at(9, 1, 9), Side.EAST));
    var span =
        List.<Form>of(
            new Form.Stamp(
                new Anchor.Named(new Name("bad"), new Name("end")),
                0,
                Map.of(at(0, 0, 0), STONE_BODY)));
    var left = List.<Form>of(new Form.Solid(box(6, 1, 6, 6, 1, 6), STONE_BODY));
    var right = List.<Form>of(new Form.Solid(box(6, 1, 6, 6, 1, 6), DIRT_EDGE));
    Map<String, Lowered> lowered =
        lower(Map.of(), Map.of("bad", bad, "span", span, "left", left, "right", right));

    CellPlanner.Planned planned = plan(lowered, seam(List.of("post")));

    assertEquals(List.of("dependency span", "terminal_outside bad"), found(planned, Code.LOWERING));
    assertEquals(List.of("structure left", "structure right"), found(planned, Code.CONFLICT));
    assertEquals(List.of(), found(planned, Code.PHYSICAL_SEAM));
    assertEquals(List.of(), found(planned, Code.PHYSICAL_MISSING_SEAM));
  }

  @Test
  void aSeamCellOutsideTheBoundsIsASeamThatIsOpenAndNotAMissingOne() {
    // The bounds end at x 15, so the only seam cell is outside them.
    var solid = new Form.Solid(box(14, 1, 4, 15, 1, 4), STONE_BODY);
    var terminal = new Form.Terminal(at(15, 1, 4), Side.EAST);

    Map<String, Lowered> lowered = lower(Map.of(), Map.of("deck", List.of(solid, terminal)));
    var composed = assertInstanceOf(Lowered.Composed.class, lowered.get("deck"));
    CellPlanner.Planned planned = plan(lowered, seam(List.of("post")));

    assertEquals(cells(), seams(composed));
    assertTrue(composed.seamOutside());
    assertEquals(List.of("open_seam deck"), found(planned, Code.PHYSICAL_SEAM));
    assertEquals(List.of(), found(planned, Code.PHYSICAL_MISSING_SEAM));
  }

  @Test
  void anElementThatSetsACellWithNoSeamGetsOneFindingWhateverTheConditionsAndKeepsItsCells() {
    // Layer 2 is air, so both cells are written.
    var solid = new Form.Solid(box(4, 2, 4, 5, 2, 4), STONE_BODY);
    var twice =
        new Conditions(
            List.of(
                new Conditions.Seam(
                    COMPONENT, "deck", new TreeSet<>(Set.of("post")), new TreeSet<>()),
                new Conditions.Seam(
                    COMPONENT, "deck", new TreeSet<>(), new TreeSet<>(Set.of("minecraft:stone")))),
            List.of());

    Map<String, Lowered> lowered = lower(Map.of(), Map.of("deck", List.of(solid)));
    CellPlanner.Planned planned = plan(lowered, twice);

    assertEquals(List.of("no_seam deck"), found(planned, Code.PHYSICAL_MISSING_SEAM));
    assertEquals(2, planned.cells().size());
    assertTrue(
        planned.findings().stream().anyMatch(finding -> !finding.code().warning()),
        "the plan blocks");
  }

  @Test
  void aTerminalNeverRaisesTheMarginOfAConditionAboveOne() {
    var solid = new Form.Solid(box(4, 1, 4, 5, 1, 4), STONE_BODY);
    var terminals =
        List.<Form>of(
            new Form.Terminal(at(4, 1, 4), Side.WEST),
            new Form.Terminal(at(5, 1, 4), Side.EAST),
            new Form.Terminal(at(5, 1, 4), Side.UP),
            new Form.Terminal(at(4, 1, 4), Side.DOWN));
    var forms = new ArrayList<Form>(List.of(solid));
    forms.addAll(terminals);
    Lowered.Composed composed =
        assertInstanceOf(Lowered.Composed.class, deck(null, forms.toArray(new Form[0])));

    // Each seam cell is one step from a cell the element sets, so the condition's margin is 1.
    for (Position seam : composed.seams()) {
      assertTrue(
          composed.cells().keySet().stream()
              .anyMatch(cell ->
                  Math.abs(cell.x() - seam.x())
                          + Math.abs(cell.y() - seam.y())
                          + Math.abs(cell.z() - seam.z())
                      == 1),
          seam.toString());
    }
    assertEquals(OptionalInt.of(1), PlanData.margin(seam(List.of("post"))));
  }

  // The plan of the elements, under the seam condition.
  private static CellPlanner.Planned plan(Map<String, Lowered> lowered, Conditions conditions) {
    List<Lowered> all = List.copyOf(lowered.values());
    var site =
        new Site(
            "minecraft:overworld",
            BOUNDS,
            List.of(),
            all.stream().map(Lowered::element).toList(),
            List.of(),
            List.of());

    return CellPlanner.plan(
        new CellPlanner.SiteInput(site, all),
        new CellPlanner.Stored(SNAPSHOT, PlanData.registry()),
        FamilyDeclarations.NONE,
        new CellPlanner.Declared(conditions, Rules.NONE, Reports.NONE));
  }

  // A seam condition of the kind `deck` that elements of the listed kinds meet.
  private static Conditions seam(List<String> kinds) {
    return new Conditions(
        List.of(new Conditions.Seam(COMPONENT, "deck", new TreeSet<>(kinds), new TreeSet<>())),
        List.of());
  }

  // The cause and name of each finding of the code, in order.
  private static List<String> found(CellPlanner.Planned planned, Code code) {
    return planned.findings().stream()
        .map(finding -> assertInstanceOf(Finding.Named.class, finding))
        .filter(named -> named.code() == code)
        .map(named -> named.cause().text() + " " + named.name())
        .sorted()
        .toList();
  }
}
