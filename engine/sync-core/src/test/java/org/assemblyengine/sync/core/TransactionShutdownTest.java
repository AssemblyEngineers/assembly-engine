package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.TWENTY_MS;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.failureOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins server shutdown when a runtime fault escapes a transaction tick.
class TransactionShutdownTest {
  /// A restoration that breaks an invariant cannot fail the transaction again, so the server shuts
  /// down instead of staying busy.
  @Test
  void anInvariantThatBreaksWhileRestoringShutsTheServerDown() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      // The write of the second unit is refused, which starts the restoration, and the write that
      // puts the first cell back is refused too.
      game.failWrites(1, 2);

      game.tickUntil(game::shutDownRequested);

      assertTrue(mod.state(KEY).progress() instanceof Progress.Restoring);
      assertEquals(
          RefusalCode.TRANSACTION_ACTIVE,
          Fixtures.refusal(mod.post(oneMore()), Route.CREATE_TRANSACTION).code());
    }
  }

  /// What a mod throws inside a game call: neither an `IllegalStateException`, an
  /// `IllegalArgumentException` nor an `UncheckedIOException`, as the `ReportedException` of a
  /// neighbor update is not.
  private static final class ModFault extends RuntimeException {
    private static final long serialVersionUID = 1L;

    ModFault() {
      super("a mod threw");
    }
  }

  private static TransactionRequest twoCellsInOneUnit() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
  }

  /// Ticks as the server does, which only logs a task that throws, until the server is asked to
  /// stop. Returns what the tasks threw past the guard.
  private static List<RuntimeException> tickUntilShutDown(FakeGame game) {
    var escaped = new ArrayList<RuntimeException>();
    for (int attempt = 0; attempt < 2000 && !game.shutDownRequested(); attempt++) {
      try {
        game.tick();
      } catch (ModFault | IllegalStateException e) {
        escaped.add(e);
      }
    }
    assertTrue(game.shutDownRequested(), "the server was never asked to stop");
    return escaped;
  }

  /// The run ended in the shutdown path: the server is asked to stop, and no other transaction is
  /// taken, because the registry still says `queued` and a restart restores from the journal.
  private static void assertShutDown(Harness mod) {
    assertTrue(mod.game.shutDownRequested());
    assertEquals(
        RefusalCode.TRANSACTION_ACTIVE,
        Fixtures.refusal(mod.post(oneMore()), Route.CREATE_TRANSACTION).code());
  }

  /// As [#assertShutDown], for a transaction that was failed first: readers see `restoring`.
  private static void assertShutDownWhileRestoring(Harness mod) {
    assertShutDown(mod);
    assertTrue(mod.state(KEY).progress() instanceof Progress.Restoring);
  }

  /// A restoration of the batch in flight that breaks, while the transaction is being failed,
  /// cannot fail it again.
  @Test
  void anInvariantThatBreaksWhileRestoringTheBatchInFlightShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      // The second cell is refused, which starts the restoration, and the write that puts the
      // first cell back is refused too.
      game.failWrites(2, 3);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(1, escaped.size());
      assertShutDownWhileRestoring(mod);
    }
  }

  /// The same, for a restoration that throws what none of the three expected exceptions are.
  @Test
  void aModThatThrowsWhileRestoringTheBatchInFlightShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      var faults =
          new ArrayDeque<RuntimeException>(
              List.of(new IllegalStateException("the game refused a cell"), new ModFault()));
      game.failCalls("writeCell", faults::remove, 2, 3);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(1, escaped.size());
      assertTrue(escaped.get(0) instanceof ModFault);
      assertShutDownWhileRestoring(mod);
    }
  }

  /// The same, in the restoration of the batches the journal holds.
  @Test
  void aModThatThrowsWhileRestoringAJournaledBatchShutsTheServerDown() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      // The write of the second unit is refused, which starts the restoration, and the mod throws
      // when the first cell is put back.
      var faults =
          new ArrayDeque<RuntimeException>(
              List.of(new IllegalStateException("the game refused a cell"), new ModFault()));
      game.failCalls("writeCell", faults::remove, 1, 2);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(1, escaped.size());
      assertTrue(escaped.get(0) instanceof ModFault);
      assertShutDownWhileRestoring(mod);
    }
  }

  /// The same, in the closing of the transaction.
  @Test
  void aModThatThrowsWhileClosingShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first write is refused, which fails the transaction, and the game time it ends with
      // cannot be read.
      game.failWrites(1);
      game.failCalls("gameTime", ModFault::new, 1);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(1, escaped.size());
      assertTrue(escaped.get(0) instanceof ModFault);
      assertShutDownWhileRestoring(mod);
    }
  }

  /// The closing pinned by the phase it fails in: a game time that cannot be read after a journaled
  /// batch was restored cannot fail the transaction again, where the same fault while writing fails
  /// and restores it.
  @Test
  void anInvariantThatBreaksWhileClosingAfterAJournaledRestoreShutsTheServerDown() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      // The write of the second unit is refused, which starts the restoration, and the game time
      // the failed state ends with cannot be read once the journaled batch is put back.
      game.failWrites(1);
      game.failCalls("gameTime", () -> new IllegalStateException("no game time"), 1);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(List.of(), escaped);
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertShutDownWhileRestoring(mod);
    }
  }

  /// A mod that throws in the first checking tick shuts the server down. A replay of the start task
  /// must not take the queued request through checking a second time.
  @Test
  void aModThatThrowsWhileCheckingShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      assertEquals(202, mod.post(request).status());
      assertInstanceOf(Progress.Queued.class, mod.state(KEY).progress());
      game.failCalls("readCell", ModFault::new, 1);
      game.repeatNextTask();

      assertThrows(ModFault.class, game::tick);
      TransactionState running = mod.state(KEY);
      assertInstanceOf(Progress.Running.class, running.progress());
      game.tick();
      game.tick();

      assertEquals(running, mod.state(KEY));
      assertEquals(List.of(), game.writes());
      assertShutDown(mod);
    }
  }

  /// The same, for a mod that throws inside a write, as the `neighborChanged` of a block or the
  /// `load` of a block entity does.
  @Test
  void aModThatThrowsWhileWritingShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      game.failCalls("writeCell", ModFault::new, 2);

      List<RuntimeException> escaped = tickUntilShutDown(game);

      assertEquals(1, escaped.size());
      assertShutDown(mod);
    }
  }

  /// The same, in the tick that receives the confirmation of a batch.
  @Test
  void aModThatThrowsWhileConfirmingABatchShutsTheServerDown() throws Exception {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();
      game.failCalls("release", ModFault::new, 1);
      mod.flush.release();

      assertThrows(ModFault.class, game::tickAfterConfirmation);

      assertShutDown(mod);
    }
  }

  /// A broken invariant after the confirmation lets the fence go fails the transaction with `fault`
  /// and restores the confirmed batch from the journal. The fence is released once, so the
  /// restoration does not release it again and the server does not shut down.
  @Test
  void aBrokenInvariantInTheTickThatConfirmsABatchFailsTheTransactionAndRestoresIt()
      throws Exception {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();
      // The chunk-save fence is let go first, then the release of the batch's chunk breaks.
      game.failCalls("release", () -> new IllegalStateException("no such ticket"), 1);
      mod.flush.release();

      game.tickAfterConfirmation();
      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertTrue(failureOf(state).message().startsWith("An invariant of the mod broke"));
      assertEquals(2, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
      assertEquals(202, mod.post(oneMore()).status());
    }
  }

  /// A mod that throws in the tick that sends the done line shuts the server down.
  @Test
  void aModThatThrowsWhileFinishingShutsTheServerDown() {
    TransactionRequest request = twoCellsInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      game.failCalls("gameTime", ModFault::new, 1);

      assertThrows(ModFault.class, game::tick);

      assertShutDown(mod);
    }
  }

  private static TransactionRequest oneMore() {
    return TxFixtures.request(
        "site-a:apply:0003", List.of(unit(TxFixtures.over(9, 5, 5, TxFixtures.DIRT))));
  }
}
