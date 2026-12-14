package org.assemblyengine.sync.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins how a transaction state carries a cleanup: only a fidelity run in state `done` holds one, a
/// fidelity run awaits its cleanup from the moment it is `done`, and the cells that differ ascend
/// by y, then z, then x.
class CleanupTest {
  private static final TransactionState.Request UNRECORDED =
      new TransactionState.Request.Unrecorded();

  @Test
  void aFidelityRunAwaitsItsCleanupWhenItIsDone() {
    TransactionState queued = fidelity(new Progress.Queued(), new Cleanup.None());

    TransactionState running = queued.advanced(1, new Progress.Running());
    TransactionState done = running.advanced(3, new Progress.Done(9));

    assertEquals(new Cleanup.None(), running.cleanup());
    assertEquals(new Cleanup.Awaiting(), done.cleanup());
    assertEquals(Purpose.FIDELITY, done.purpose());
  }

  @Test
  void aFidelityRunThatFailsHasNoCleanup() {
    TransactionState queued = fidelity(new Progress.Queued(), new Cleanup.None());

    TransactionState failed = queued.advanced(0, new Progress.Failed(failure(), 9, List.of()));

    assertEquals(new Cleanup.None(), failed.cleanup());
  }

  @Test
  void aPlanTransactionThatIsDoneHasNoCleanup() {
    var queued = new TransactionState("a", UNRECORDED, 3, 0, new Progress.Queued());

    TransactionState done = queued.advanced(3, new Progress.Done(9));

    assertEquals(new Cleanup.None(), done.cleanup());
    assertEquals(Purpose.PLAN, done.purpose());
  }

  @Test
  void onlyAFidelityRunThatIsDoneHoldsACleanup() {
    assertRefusedAt("", () -> fidelity(new Progress.Done(9), new Cleanup.None()));
    assertRefusedAt("/cleanup", () -> fidelity(new Progress.Running(), new Cleanup.Awaiting()));
    assertRefusedAt(
        "/cleanup",
        () ->
            new TransactionState(
                "a",
                UNRECORDED,
                3,
                3,
                new Progress.Done(9),
                Purpose.PLAN,
                new Cleanup.Restoring()));
  }

  @Test
  void aCleanupMovesOnWithTheRestOfTheStateKept() {
    TransactionState awaiting = fidelity(new Progress.Done(9), new Cleanup.Awaiting());

    TransactionState restored =
        awaiting.withCleanup(new Cleanup.Restored(List.of(new Position(1, 64, 1))));

    assertEquals(
        new TransactionState(
            "a",
            UNRECORDED,
            3,
            3,
            new Progress.Done(9),
            Purpose.FIDELITY,
            new Cleanup.Restored(List.of(new Position(1, 64, 1)))),
        restored);
  }

  @Test
  void theCellsThatDifferAscendByYThenZThenX() {
    var low = new Position(5, 64, 5);
    var nextX = new Position(6, 64, 5);
    var nextZ = new Position(0, 64, 6);
    var nextY = new Position(0, 65, 0);

    assertEquals(4, new Cleanup.Restored(List.of(low, nextX, nextZ, nextY)).differing().size());
    assertRefusedAt("/differing/1", () -> new Cleanup.Restored(List.of(nextX, low)));
    assertRefusedAt("/differing/1", () -> new Cleanup.Restored(List.of(nextY, nextZ)));
    assertRefusedAt("/differing/1", () -> new Cleanup.Restored(List.of(low, low)));
  }

  private static TransactionState fidelity(Progress progress, Cleanup cleanup) {
    long written = progress instanceof Progress.Queued ? 0 : 3;
    return new TransactionState("a", UNRECORDED, 3, written, progress, Purpose.FIDELITY, cleanup);
  }

  private static Failure failure() {
    return new Failure(FailureCode.FAULT, "A batch broke.", List.of(), 0);
  }

  private static void assertRefusedAt(String pointer, Runnable construct) {
    Violation violation = assertThrows(Violation.class, construct::run);
    assertEquals(pointer, violation.pointer());
  }
}
