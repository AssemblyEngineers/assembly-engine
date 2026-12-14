package org.assemblyengine.authoring.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ReadOnlyBufferException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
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

  private static Handle handle(Name name) {
    return new Handle(name, List.of(Axis.X), 1);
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
  void aStoppedSolveKeepsItsStopsInOrder() {
    var stopped =
        new Stopped("why", List.of(new Stop("2", CELL), new Stop("1", CELL), new Stop("3", CELL)));

    assertEquals(List.of("2", "1", "3"), stopped.stops().stream().map(Stop::reason).toList());
    assertThrows(NullPointerException.class, () -> new Stopped(null, List.of()));
    assertThrows(NullPointerException.class, () -> new Stop("x", null));
  }
}
