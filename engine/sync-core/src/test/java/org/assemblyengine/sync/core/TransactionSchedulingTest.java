package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.batchSizes;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.writtenPositions;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.ended;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins transaction write order, lifecycle transitions, tick and batch limits, and server
/// availability after a transaction ends.
class TransactionSchedulingTest {
  private static final long TEN_MS = 10_000_000L;
  private static final long FIVE_MS = 5_000_000L;

  /// The units and their cells are written in the order the request lists them, and the transaction
  /// ends `done` with the tick it ended in.
  @Test
  void writesTheCellsInTheOrderTheRequestListsThemAndEndsDone() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(3, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(1, 5, 5, TxFixtures.AIR, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      // The units in order, and each unit's cells in the order it lists them, which
      // here is not ascending, so a sorted write would be told apart.
      assertEquals(List.of(at(3, 5, 5), at(1, 5, 5), at(2, 5, 5)), writtenPositions(game));
      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(3, state.cells());
      assertEquals(3, state.written());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertQuiet(mod);
    }
  }

  /// The state moves from queued to running to done.
  @Test
  void theStateMovesOnlyFromQueuedToRunningToDone() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      var seen = new ArrayList<String>();

      game.tickUntil(() -> {
        TransactionState state = mod.state(KEY);
        if (seen.isEmpty() || !seen.get(seen.size() - 1).equals(state.progress().state())) {
          seen.add(state.progress().state());
        }
        return ended(state);
      });

      assertEquals(List.of("queued", "running", "done"), seen);
    }
  }

  /// A failure goes through restoring to failed.
  @Test
  void aFailedTransactionMovesFromRunningToRestoringToFailed() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(at(1, 5, 5));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      var seen = new ArrayList<String>();

      game.tickUntil(() -> {
        TransactionState state = mod.state(KEY);
        if (seen.isEmpty() || !seen.get(seen.size() - 1).equals(state.progress().state())) {
          seen.add(state.progress().state());
        }
        return ended(state);
      });

      assertEquals(List.of("queued", "running", "restoring", "failed"), seen);
    }
  }

  /// An accepted request is `queued` with nothing written.
  @Test
  void aTransactionNeverRunsInTheTickThatAcceptedIt() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      assertEquals(List.of(), game.writes());
      assertEquals(0, mod.state(KEY).written());
      assertTrue(mod.state(KEY).progress() instanceof Progress.Queued);
    }
  }

  /// A unit moves its entities once, after every write of the unit, and only out of the cells it
  /// changed, so a cell that already held its `write` is left as it was.
  @Test
  void aUnitRelocatesOnceAfterAllItsWritesFromTheCellsItChanged() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(2, 5, 5, TxFixtures.DIRT, TxFixtures.DIRT),
                    TxFixtures.cell(3, 5, 5, TxFixtures.AIR, TxFixtures.DIRT)),
                unit(
                    TxFixtures.cell(4, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(5, 5, 5, TxFixtures.AIR, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(
          List.of(
              new FakeGame.Relocation(List.of(at(1, 5, 5), at(3, 5, 5)), 2),
              new FakeGame.Relocation(List.of(at(4, 5, 5), at(5, 5, 5)), 4)),
          game.relocations());
    }
  }

  /// A batch holds at most 4,096 cells, and whole units.
  @Test
  void aBatchHoldsAtMost4096CellsAndWholeUnitsOnly() throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                TxFixtures.grid(0, 4000),
                TxFixtures.grid(4000, 96),
                TxFixtures.grid(4096, 1),
                TxFixtures.grid(4097, 4096)));
    // The grid's chunks are 0 to 3 and its reach -1 to 4, so the chunks to 5 are full.
    var game = worldFor(request).full(TxFixtures.WORLD, -2, -2, 5, 5);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      // 4000 and 96 make 4096 and fit; one more cell does not, and a unit of 4096 stands alone.
      assertEquals(List.of(4096, 1, 4096), batchSizes(mod, KEY));
      assertEquals(8193, mod.state(KEY).written());
    }
  }

  /// A tick yields between units once 20 ms are spent.
  @Test
  void aTickEndsTheBatchOnceTwentyMillisecondsAreSpentAndNeverSplitsAUnit() throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                TxFixtures.grid(0, 1),
                TxFixtures.grid(1, 1),
                TxFixtures.grid(2, 1),
                TxFixtures.grid(3, 1),
                TxFixtures.grid(4, 1)));
    var game = worldFor(request).nanosPerReading(TEN_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      var writtenByTick = new ArrayList<Integer>();

      game.tickUntil(() -> {
        writtenByTick.add(game.writes().size());
        return ended(mod.state(KEY));
      });

      // Two readings of ten milliseconds make twenty: the batch is two units, then two, then one.
      assertEquals(List.of(2, 2, 1), batchSizes(mod, KEY));
      List<Integer> distinct = writtenByTick.stream().distinct().toList();
      assertEquals(List.of(0, 2, 4, 5), distinct);
    }
  }

  /// A tick that has spent less than 20 ms goes on.
  @Test
  void aTickThatHasSpentLessThanTwentyMillisecondsKeepsWriting() throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                TxFixtures.grid(0, 1),
                TxFixtures.grid(1, 1),
                TxFixtures.grid(2, 1),
                TxFixtures.grid(3, 1),
                TxFixtures.grid(4, 1)));
    var game = worldFor(request).nanosPerReading(FIVE_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      // Readings of 5, 10 and 15 milliseconds after the batch began leave it open; the one of 20
      // ends it, so the fifth unit starts a batch.
      assertEquals(List.of(4, 1), batchSizes(mod, KEY));
    }
  }

  @Test
  void aTransactionThatEndedFreesTheServerButNotItsKey() {
    TransactionRequest first =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest second =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(worldFor(first), second);
    try (var mod = Harness.over(game)) {
      mod.post(first);
      runToEnd(mod);

      Reply again = mod.post(first);
      Reply next = mod.post(second);

      assertEquals(409, again.status());
      assertEquals(202, next.status());
    }
  }

  @Test
  void aFailedTransactionAlsoFreesTheServer() {
    TransactionRequest first =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest second =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(worldFor(first), second).stuckAt(at(1, 5, 5));
    try (var mod = Harness.over(game)) {
      mod.post(first);
      runToEnd(mod);

      Reply next = mod.post(second);

      assertEquals(202, next.status());
    }
  }
}
