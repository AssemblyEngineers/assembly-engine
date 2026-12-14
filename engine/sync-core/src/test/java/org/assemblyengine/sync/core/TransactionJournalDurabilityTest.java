package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.failureOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins journal durability, flush fencing, stalls and shutdown using a fake game whose ticks and
/// journal flushes a test controls.
class TransactionJournalDurabilityTest {
  // Journal and fence.

  /// A batch counts as written only once its flush is confirmed, and the chunk-save fence holds its
  /// chunks until then.
  @Test
  void aBatchCountsAsWrittenOnlyOnceItsFlushIsConfirmedAndItsChunksStayUnsavedUntilThen()
      throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      mod.flush.holdNext();
      game.tick();
      game.tick();
      mod.flush.awaitHeld();

      // The cells are written in memory, but the flush that holds their journal line is not
      // confirmed: nothing counts as written, and a save must not reach them.
      TransactionState waiting = mod.state(KEY);
      assertTrue(waiting.progress() instanceof Progress.Running, waiting.toString());
      assertEquals(0, waiting.written());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertTrue(mod.transactions.fence.holds(TxFixtures.WORLD, 0, 0));
      assertTrue(mod.transactions.fence.holds(TxFixtures.WORLD, 2, 2));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 1, 1));
      game.save(mod.transactions.fence);
      assertEquals(TxFixtures.STONE, game.diskAt(TxFixtures.WORLD, 2, 5, 5));
      assertEquals(TxFixtures.STONE, game.diskAt(TxFixtures.WORLD, 33, 5, 33));

      mod.flush.release();
      game.tickAfterConfirmation();

      assertEquals(3, mod.state(KEY).written());
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 0, 0));
      game.save(mod.transactions.fence);
      assertEquals(TxFixtures.DIRT, game.diskAt(TxFixtures.WORLD, 2, 5, 5));
      assertEquals(TxFixtures.DIRT, game.diskAt(TxFixtures.WORLD, 33, 5, 33));
      runToEnd(mod);
      assertQuiet(mod);
    }
  }

  /// The fence holds the chunk the cell is in, which rounds down below zero.
  @Test
  void aCellBelowZeroIsFencedInTheChunkBelowZero() throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(-1, 5, -1, TxFixtures.DIRT),
                    TxFixtures.over(-16, 5, -16, TxFixtures.DIRT))));
    // The reach of -16 holds chunk -2, so the chunks to -3 are full.
    var game = worldFor(request).full(TxFixtures.WORLD, -3, -3, 4, 4);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      mod.flush.holdNext();
      game.tick();
      game.tick();
      mod.flush.awaitHeld();

      // -1 and -16 both lie in chunk -1: a chunk is 16 wide and rounds down, not toward zero. The
      // reach is chunks -1 and 0 in x and z for -1, and -2 and -1 for -16: seven chunks, retained,
      // of which only the one with cells is fenced, since nothing is written in the others.
      assertEquals(7, game.retainedNow());
      assertTrue(mod.transactions.fence.holds(TxFixtures.WORLD, -1, -1));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, -2, -2));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 0, 0));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, -1, 0));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 0, -1));

      mod.flush.release();
      runToEnd(mod);
      assertQuiet(mod);
    }
  }

  /// A journal that cannot be written fails the transaction with `fault`.
  @Test
  void aJournalLineThatCannotBeWrittenFailsTheTransactionWithFaultAndRestoresIt() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();

      mod.flush.failNext();

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertEquals(0, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }

  @Test
  void aFlushStalledForTheStallTimeFailsTheTransactionRestoresItAndShutsTheServerDown()
      throws Exception {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.stallingAfter(game, Duration.ofMillis(100))) {
      mod.post(request);

      mod.flush.holdNext();
      game.tick();
      game.tick();
      mod.flush.awaitHeld();
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.DURABILITY_STALLED, failureOf(state).code());
      assertEquals(0, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      assertQuiet(mod);
      mod.flush.release();
    }
  }

  /// The same, for the line that says the transaction is done.
  @Test
  void aStallBeforeTheDoneLineIsDurableLeavesTheTransactionRunningThenRestoresEverything()
      throws Exception {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.stallingAfter(game, Duration.ofMillis(200))) {
      mod.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();

      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();

      // Every cell is written and confirmed, but the line that says so is not durable yet.
      TransactionState waiting = mod.state(KEY);
      assertTrue(waiting.progress() instanceof Progress.Running, waiting.toString());
      assertEquals(1, waiting.written());

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.DURABILITY_STALLED, failureOf(state).code());
      assertEquals(1, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      mod.flush.release();
    }
  }

  /// A client never reads `done` for a transaction a crash would restore.
  @Test
  void theDoneStateAppearsOnlyOnceTheDoneLineIsDurable() throws Exception {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();

      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();

      assertTrue(mod.state(KEY).progress() instanceof Progress.Running);

      mod.flush.release();
      game.tickAfterConfirmation();

      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
    }
  }

  /// A flush stalled for the stall time under the line that says the transaction failed leaves it
  /// `failed` with its own code, and shuts the server down.
  @Test
  void aFailedLineThatStallsStillShowsFailedAndShutsTheServerDown() throws Exception {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    game.change(TxFixtures.WORLD, 1, 5, 5, TxFixtures.AIR);
    try (var mod = Harness.stallingAfter(game, Duration.ofMillis(100))) {
      mod.post(request);

      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();

      runToEnd(mod);

      assertEquals(FailureCode.EXPECTATION_FAILED, failureOf(mod.state(KEY)).code());
      assertTrue(game.shutDownRequested());
      mod.flush.release();
    }
  }

  /// When neither the done line nor the failed line reaches the registry, it still says `queued`,
  /// so the server shuts down and takes no other transaction, which could write the cells a restart
  /// would restore. The done line that failed fails the transaction with `fault`. The failed line
  /// that cannot be made durable shuts the server down without accepting another transaction.
  @Test
  void aTransactionWhoseEndCannotBeJournaledShutsTheServerDownAndTakesNoOtherTransaction() {
    TransactionRequest first =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest second =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(first);
    try (var mod = Harness.over(game)) {
      mod.post(first);
      game.tick();
      game.tick();
      game.awaitQueued();

      // The done line fails and is cut off, the failure is restored, and its failed line fails too.
      mod.flush.failFlushes(true, false, true, false);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      Reply refused = mod.post(second);
      assertEquals(409, refused.status());
      assertEquals(
          RefusalCode.TRANSACTION_ACTIVE,
          Fixtures.refusal(refused, Route.CREATE_TRANSACTION).code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// A journal that lost track of the end of its file ends the transaction like a stalled one does,
  /// and the server takes no other transaction.
  @Test
  void aJournalThatCannotCutALineOffItsFileShutsTheServerDown() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest second =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();

      // The done line fails and so does the flush of its cut.
      mod.flush.failFlushes(true, true);

      runToEnd(mod);

      assertEquals(FailureCode.FAULT, failureOf(mod.state(KEY)).code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      Reply refused = mod.post(second);
      assertEquals(409, refused.status());
      assertEquals(
          RefusalCode.TRANSACTION_ACTIVE,
          Fixtures.refusal(refused, Route.CREATE_TRANSACTION).code());
    }
  }

  /// One unit that spans chunks 0, 1 and 2, every cell writing dirt over stone. The journal holds
  /// the request, then what each batch changed.
  @Test
  void theJournalHoldsTheRequestFirstAndThenEachBatchWithWhatTheCellsHeld() throws IOException {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      String file = JournalLines.fileOf(Harness.idOf(KEY));
      try (var journal = new Journal(game.journalDirectory(), Journal::force)) {
        List<Journal.Span> spans = journal.scan(file);
        JournalLines.BatchLine batch = JournalLines.batchOf(journal.read(file, spans.get(1)));

        assertEquals(2, spans.size());
        assertEquals(request, JournalLines.accepted(journal.read(file, spans.get(0))));
        assertEquals(
            List.of(new CellChange(at(1, 5, 5), TxFixtures.STONE, TxFixtures.DIRT)),
            batch.changes());
        assertEquals(List.of(), batch.collateral());
      }
    }
  }
}
