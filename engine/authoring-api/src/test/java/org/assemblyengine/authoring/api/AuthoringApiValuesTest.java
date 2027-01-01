package org.assemblyengine.authoring.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.stream.LongStream;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pins what the authoring API's records check of what they are given.
class AuthoringApiValuesTest {
  private static final Name A = new Name("a");
  private static final Name B = new Name("b");
  private static final Name C = new Name("c");
  private static final Point ORIGIN = new Point(0, 0, 0);
  private static final Tool TOOL =
      new Tool() {
        @Override
        public Session begin(org.assemblyengine.extension.api.Element element) {
          throw new UnsupportedOperationException();
        }

        @Override
        public Session scratch(Name kind, Name element) {
          throw new UnsupportedOperationException();
        }
      };
  private static final Solver SOLVER = (problem, job) -> new Stopped("", List.of());
  private static final Box CELL = new Box(new Position(0, 0, 0), new Position(0, 0, 0));

  @Test
  void picksKeepExplicitNamesAndDistinguishOwners() {
    var id = new Aspect.Id("example.one", A);
    var kinds = new ArrayList<>(List.of(C, B));
    var pick = new Pick(A, kinds, 0, 64, id);
    kinds.clear();
    assertEquals(List.of(C, B), pick.kinds());
    assertEquals(Optional.of(id), pick.aspect());
    assertEquals(pick, new Pick(A, List.of(C, B), 0, 64, id));
    assertNotEquals(pick, new Pick(A, List.of(C, B), 0, 64, new Aspect.Id("example.two", A)));
    assertNotEquals(pick, new Pick(A, List.of(C, B), 0, 64));
    assertEquals(Optional.empty(), new Pick(A, List.of(B), 1, 1).aspect());
    assertEquals(List.of(), new Pick(A, List.of(), 1, 1, id).kinds());
    assertThrows(IllegalArgumentException.class, () -> new Pick(A, List.of(), 1, 1));
    assertThrows(IllegalArgumentException.class, () -> new Pick(A, List.of(B, B), 1, 1, id));
    assertThrows(IllegalArgumentException.class, () -> new Pick(A, List.of(), -1, 1, id));
    assertThrows(IllegalArgumentException.class, () -> new Pick(A, List.of(), 2, 1, id));
    assertThrows(IllegalArgumentException.class, () -> new Pick(A, List.of(), 1, 65, id));
    assertThrows(NullPointerException.class, () -> new Pick(A, List.of(B), 1, 1, (Aspect.Id) null));
    assertThrows(NullPointerException.class, () -> new Pick(A, Arrays.asList(B, null), 1, 1, id));
  }

  private static Handle handle(Name name) {
    return new Handle(name, List.of(Axis.X), 1);
  }

  @Test
  void designRowsKeepWrittenFieldsAndListsIndependentOfTheCaller() {
    var fields = new LinkedHashMap<Name, DesignValue>();
    fields.put(B, new DesignValue.Word(C));
    fields.put(A, new DesignValue.IntegerValue(0));
    var records = new DesignValue.Records(List.of(fields));
    var names = new ArrayList<>(List.of(A, C, A));
    var row = new DesignRow("test", A, B, C, names, false, fields);
    fields.clear();
    names.clear();
    assertEquals(List.of(A, C, A), row.referenced());
    assertEquals(List.of(A, B), List.copyOf(row.written().keySet()));
    assertEquals(row.written(), records.values().getFirst());
    assertThrows(UnsupportedOperationException.class, () -> row.referenced().clear());
    assertThrows(UnsupportedOperationException.class, () -> row.written().clear());
    assertThrows(UnsupportedOperationException.class, () -> records.values().getFirst().clear());
    assertThrows(IllegalArgumentException.class, () -> new DesignKey(A, records));
    assertThrows(
        NullPointerException.class, () -> new DesignRow("test", A, B, C, List.of(), false, null));
  }

  @Test
  void aToolNeedsItsKindsEachOnce() {
    assertThrows(
        IllegalArgumentException.class, () -> new ToolDeclaration(A, List.of(), List.of(), TOOL));
    // The repeat is neither of the first two kinds, nor next to its first.
    assertThrows(
        IllegalArgumentException.class,
        () -> new ToolDeclaration(A, List.of(A, B, C, B), List.of(), TOOL));
    assertEquals(
        List.of(A, B, C), new ToolDeclaration(A, List.of(A, B, C), List.of(), TOOL).kinds());
  }

  @Test
  void aToolHasNoTwoHandlesOfOneName() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new ToolDeclaration(A, List.of(A), List.of(handle(A), handle(B), handle(A)), TOOL));
    assertEquals(
        2,
        new ToolDeclaration(A, List.of(A), List.of(handle(A), handle(B)), TOOL).handles().size());
  }

  @Test
  void aToolRefusesNullsAndCopiesItsLists() {
    assertThrows(
        NullPointerException.class, () -> new ToolDeclaration(null, List.of(A), List.of(), TOOL));
    assertThrows(NullPointerException.class, () -> new ToolDeclaration(A, null, List.of(), TOOL));
    assertThrows(NullPointerException.class, () -> new ToolDeclaration(A, List.of(A), null, TOOL));
    assertThrows(
        NullPointerException.class, () -> new ToolDeclaration(A, List.of(A), List.of(), null));
    assertThrows(
        NullPointerException.class,
        () -> new ToolDeclaration(A, Arrays.asList(A, null), List.of(), TOOL));

    var kinds = new ArrayList<>(List.of(A));
    var tool = new ToolDeclaration(A, kinds, List.of(), TOOL);
    kinds.add(B);
    assertEquals(List.of(A), tool.kinds());
  }

  @Test
  void aSolverNeedsItsKindsEachOnce() {
    assertThrows(IllegalArgumentException.class, () -> new SolverDeclaration(A, List.of(), SOLVER));
    assertThrows(
        IllegalArgumentException.class,
        () -> new SolverDeclaration(A, List.of(C, A, B, A), SOLVER));
    assertThrows(NullPointerException.class, () -> new SolverDeclaration(A, List.of(A), null));
    assertEquals(List.of(B, A), new SolverDeclaration(A, List.of(B, A), SOLVER).kinds());
  }

  @Test
  void aHandleHoldsItsAxesInOrderEachOnce() {
    assertEquals(
        List.of(Axis.X, Axis.Y, Axis.Z), new Handle(A, List.of(Axis.Z, Axis.X, Axis.Y), 1).axes());
    assertEquals(List.of(Axis.Y, Axis.Z), new Handle(A, List.of(Axis.Z, Axis.Y), 1).axes());
    assertThrows(IllegalArgumentException.class, () -> new Handle(A, List.of(), 1));
    assertThrows(
        IllegalArgumentException.class, () -> new Handle(A, List.of(Axis.X, Axis.Y, Axis.X), 1));
  }

  @Test
  void aHandleSnapsByAtLeastOne() {
    assertThrows(IllegalArgumentException.class, () -> new Handle(A, List.of(Axis.X), 0));
    assertThrows(IllegalArgumentException.class, () -> new Handle(A, List.of(Axis.X), -5));
    assertEquals(1, new Handle(A, List.of(Axis.X), 1).snap());
  }

  @Test
  void aRangeIsRefusedWhenItsMinIsAboveItsMaxOnAnyAxis() {
    assertThrows(IllegalArgumentException.class, () -> new Range(new Point(1, 0, 0), ORIGIN));
    assertThrows(IllegalArgumentException.class, () -> new Range(new Point(0, 1, 0), ORIGIN));
    assertThrows(IllegalArgumentException.class, () -> new Range(new Point(0, 0, 1), ORIGIN));
    assertEquals(ORIGIN, new Range(ORIGIN, ORIGIN).max());
    assertEquals(new Point(-1, -2, -3), new Range(new Point(-1, -2, -3), ORIGIN).min());
  }

  @Test
  void aPointsIndexIsAtLeastZero() {
    assertThrows(
        IllegalArgumentException.class, () -> new HandlePoint(A, -1, ORIGIN, Optional.empty()));
    assertThrows(NullPointerException.class, () -> new HandlePoint(A, 0, ORIGIN, null));
    assertEquals(0, new HandlePoint(A, 0, ORIGIN, Optional.empty()).index());
  }

  @Test
  void aStateHoldsOnePointOfEachHandleAndIndex() {
    var proposal = new Proposal(List.of());
    HandlePoint a0 = new HandlePoint(A, 0, ORIGIN, Optional.empty());
    HandlePoint a1 = new HandlePoint(A, 1, ORIGIN, Optional.empty());
    HandlePoint b0 = new HandlePoint(B, 0, ORIGIN, Optional.empty());

    assertThrows(
        IllegalArgumentException.class, () -> new State(List.of(a0, b0, a1, a0), proposal));
    assertEquals(3, new State(List.of(a0, a1, b0), proposal).handles().size());
    assertThrows(NullPointerException.class, () -> new State(List.of(a0), null));
  }

  /// The cells of a row along x from a place, one for each step.
  private static List<Position> row(long x, int length) {
    return LongStream.range(x, x + length).mapToObj(at -> new Position(at, 0, 0)).toList();
  }

  private static void refusesCells(Position... cells) {
    assertThrows(IllegalArgumentException.class, () -> new RangeLine(A, 0, List.of(cells)));
  }

  @Test
  void aRangeLineStepsAtMostOneCellInPlanAndNeverStaysWhereItIs() {
    var origin = new Position(0, 0, 0);
    var east = new Position(1, 0, 0);

    refusesCells(origin, origin);
    refusesCells(origin, new Position(2, 0, 0));
    refusesCells(origin, new Position(0, 0, 2));
    refusesCells(origin, new Position(-2, 0, 0));
    refusesCells(origin, new Position(0, 0, -2));
    var diagonal = new Position(1, 0, 1);
    var above = new Position(1, 5, 1);
    assertEquals(4, new RangeLine(A, 0, List.of(origin, diagonal, above, origin)).cells().size());
    assertEquals(3, new RangeLine(A, 0, List.of(origin, east, origin)).cells().size());
  }

  @Test
  void aRangeLineStaysInTheWorld() {
    long limit = 30_000_000;
    new RangeLine(A, 0, List.of(new Position(limit, limit, limit)));
    new RangeLine(A, 0, List.of(new Position(-limit, -limit, -limit)));

    for (long past : List.of(limit + 1, -limit - 1, Long.MIN_VALUE, Long.MAX_VALUE)) {
      refusesCells(new Position(past, 0, 0));
      refusesCells(new Position(0, past, 0));
      refusesCells(new Position(0, 0, past));
    }
  }

  @Test
  void aRangeLineHasCellsAndAStationForEachOfThem() {
    refusesCells();
    new RangeLine(A, 0, row(0, RangeLine.MAX_CELLS));
    assertThrows(
        IllegalArgumentException.class, () -> new RangeLine(A, 0, row(0, RangeLine.MAX_CELLS + 1)));

    new RangeLine(A, Long.MAX_VALUE - 1, row(0, 2));
    new RangeLine(A, Long.MIN_VALUE, row(0, 2));
    assertThrows(IllegalArgumentException.class, () -> new RangeLine(A, Long.MAX_VALUE, row(0, 2)));
  }

  @Test
  void aRangeLineRefusesNullsAndCopiesItsCells() {
    var cells = new ArrayList<>(row(0, 2));
    var line = new RangeLine(A, 7, cells);
    cells.clear();

    assertEquals(row(0, 2), line.cells());
    assertThrows(UnsupportedOperationException.class, () -> line.cells().clear());
    assertThrows(NullPointerException.class, () -> new RangeLine(null, 0, row(0, 1)));
    assertThrows(NullPointerException.class, () -> new RangeLine(A, 0, null));
    assertThrows(
        NullPointerException.class, () -> new RangeLine(A, 0, Arrays.asList((Position) null)));
  }

  @Test
  void aStateHoldsOneLineOfEachRangeAndNoMoreCellsThanOneLineCan() {
    var proposal = new Proposal(List.of());
    var first = new RangeLine(B, 0, row(0, RangeLine.MAX_CELLS - 1));
    var second = new RangeLine(A, 0, row(0, 1));
    var both = new State(List.of(), proposal, List.of(), List.of(first, second));

    assertEquals(List.of(first, second), both.lines());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new State(
                List.of(), proposal, List.of(), List.of(first, new RangeLine(A, 0, row(0, 2)))));
    assertThrows(
        IllegalArgumentException.class,
        () -> new State(List.of(), proposal, List.of(), List.of(second, second)));
    assertThrows(NullPointerException.class, () -> new State(List.of(), proposal, List.of(), null));
    assertEquals(List.of(), new State(List.of(), proposal).lines());
    assertEquals(List.of(), new State(List.of(), proposal, List.of()).lines());
  }

  @Test
  void aProposalHoldsOneEditOfEachMember() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Proposal(List.of(new Edit(A, "1"), new Edit(B, "2"), new Edit(A, "3"))));
    assertEquals(2, new Proposal(List.of(new Edit(A, "1"), new Edit(B, "1"))).edits().size());
    assertThrows(NullPointerException.class, () -> new Edit(A, null));
  }

  @Test
  void aSolutionHoldsAReadOnlyCopyOfItsBuffersRemainingBytes() {
    ByteBuffer given = ByteBuffer.wrap(new byte[] {9, 1, 2, 3});
    given.position(1);
    var solution =
        new Solution(A, given, "done", List.of(new Stop("b", CELL), new Stop("a", CELL)));
    given.put(1, (byte) 7);

    assertEquals(1, given.position(), "the buffer given is left where it was");
    ByteBuffer data = solution.data();
    assertEquals(3, data.remaining());
    assertEquals(1, data.get());
    assertEquals(ByteBuffer.wrap(new byte[] {1, 2, 3}), solution.data(), "each read starts afresh");
    assertTrue(data.isReadOnly());
    assertThrows(ReadOnlyBufferException.class, () -> solution.data().put(0, (byte) 0));
    assertEquals(List.of("b", "a"), solution.stops().stream().map(Stop::reason).toList());
  }

  @Test
  void aSolutionGivesEachSolvedMemberOnce() {
    var first = new SolvedMember(B, ByteBuffer.allocate(0));
    var second = new SolvedMember(C, ByteBuffer.allocate(0));
    var others = new ArrayList<>(List.of(second, first));
    var solution = solutionOfOthers(others);
    others.clear();

    assertEquals(List.of(second, first), solution.others(), "the order given is kept");
    assertThrows(UnsupportedOperationException.class, () -> solution.others().clear());
    var repeated =
        assertThrows(IllegalArgumentException.class, () -> solutionOfOthers(List.of(first, first)));
    assertEquals("a solution gives the member b twice", repeated.getMessage());
    var again =
        assertThrows(
            IllegalArgumentException.class,
            () -> solutionOfOthers(List.of(new SolvedMember(A, ByteBuffer.allocate(0)))));
    assertEquals("a solution gives the member a twice", again.getMessage());
    assertThrows(NullPointerException.class, () -> solutionOfOthers(null));
    assertThrows(
        NullPointerException.class, () -> solutionOfOthers(Arrays.asList((SolvedMember) null)));
  }

  private static Solution solutionOfOthers(List<SolvedMember> others) {
    return new Solution(A, ByteBuffer.allocate(0), "", List.of(), List.of(), List.of(), others);
  }

  @Test
  void aSolvedMemberHoldsAReadOnlyCopyOfItsBuffersRemainingBytes() {
    ByteBuffer given = ByteBuffer.wrap(new byte[] {9, 1, 2, 3});
    given.position(1);
    var solved = new SolvedMember(B, given);
    given.put(1, (byte) 7);

    assertEquals(1, given.position(), "the buffer given is left where it was");
    ByteBuffer data = solved.data();
    assertEquals(1, data.get());
    assertEquals(ByteBuffer.wrap(new byte[] {1, 2, 3}), solved.data(), "each read starts afresh");
    assertTrue(data.isReadOnly());
    assertThrows(NullPointerException.class, () -> new SolvedMember(null, given));
    assertThrows(NullPointerException.class, () -> new SolvedMember(B, null));
  }

  @Test
  void aStoppedSolveKeepsItsStopsInOrder() {
    var stopped =
        new Stopped("why", List.of(new Stop("2", CELL), new Stop("1", CELL), new Stop("3", CELL)));

    assertEquals(List.of("2", "1", "3"), stopped.stops().stream().map(Stop::reason).toList());
    assertThrows(NullPointerException.class, () -> new Stopped(null, List.of()));
    assertThrows(NullPointerException.class, () -> new Stop("x", null));
  }
}
