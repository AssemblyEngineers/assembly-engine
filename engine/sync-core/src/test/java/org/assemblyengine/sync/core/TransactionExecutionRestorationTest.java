package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.skippedOf;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.writtenPositions;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.TWENTY_MS;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.failureOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins restoration after failed writes, including reverse write order, external changes and
/// faults.
class TransactionExecutionRestorationTest {
  /// The earlier batches are restored, newest first.
  @Test
  void aBatchIsCheckedAgainInTheTickItIsWrittenAndFailsTheTransactionAndRestoresTheEarlierOnes() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      // Every unit passed its check, one to a tick, and the first two are written and confirmed.
      game.tickUntil(() -> mod.state(KEY).written() == 2);

      // Then a player changes the third cell before the tick that would write it.
      game.change(TxFixtures.WORLD, 3, 5, 5, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failureOf(state).code());
      assertEquals(List.of(new Place.AtCell(at(3, 5, 5))), failureOf(state).places());
      // The batch that failed was not written; the earlier two are restored newest first.
      assertEquals(
          List.of(at(1, 5, 5), at(2, 5, 5), at(2, 5, 5), at(1, 5, 5)), writtenPositions(game));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 3, 5, 5));
      assertEquals(2, state.written());
      assertQuiet(mod);
    }
  }

  // Restoring.

  /// `no_safe_position`, and the batch in flight restored.
  @Test
  void aBatchInFlightIsRestoredLastCellFirstWhenAnEntityHasNowhereToGo() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(2, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(3, 5, 5, TxFixtures.AIR, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(at(3, 5, 5));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.NO_SAFE_POSITION, failureOf(state).code());
      assertEquals(List.of(new Place.AtCell(at(3, 5, 5))), failureOf(state).places());
      assertEquals(
          List.of(at(1, 5, 5), at(2, 5, 5), at(3, 5, 5), at(3, 5, 5), at(2, 5, 5), at(1, 5, 5)),
          writtenPositions(game));
      assertEquals(0, state.written());
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 3, 5, 5));
      assertQuiet(mod);
    }
  }

  /// The cell is restored exactly, not to its `expect`.
  @Test
  void aRestoredCellGetsWhatItHeldBeforeNotWhatTheRequestExpected() {
    var masks =
        Map.of(
            "minecraft:dirt",
            new Mask(List.of(), List.of(), List.of("minecraft:grass_block")),
            "minecraft:grass_block",
            new Mask(List.of("snowy"), List.of(), List.of("minecraft:dirt")));
    TransactionRequest request =
        TxFixtures.request(
            KEY, masks, List.of(unit(TxFixtures.cell(1, 5, 5, TxFixtures.DIRT, TxFixtures.STONE))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.grass("true")).stuckAt(at(1, 5, 5));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(TxFixtures.grass("true"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  @Test
  void restoringSkipsAndReportsEachCellSomeoneElseChangedAscendingByYThenZThenX() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(5, 9, 5, TxFixtures.DIRT),
                    TxFixtures.over(3, 2, 7, TxFixtures.DIRT),
                    TxFixtures.over(8, 2, 1, TxFixtures.DIRT),
                    TxFixtures.over(1, 1, 1, TxFixtures.DIRT)),
                unit(TxFixtures.over(9, 9, 9, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 4);

      var player =
          new Content.Plain("minecraft:oak_stairs", Map.of("facing", "north", "half", "top"));
      game.change(TxFixtures.WORLD, 5, 9, 5, player);
      game.change(TxFixtures.WORLD, 3, 2, 7, TxFixtures.AIR);
      game.change(TxFixtures.WORLD, 8, 2, 1, TxFixtures.AIR);
      // Failing the next batch is what starts the restoration.
      game.change(TxFixtures.WORLD, 9, 9, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failureOf(state).code());
      assertEquals(List.of(at(8, 2, 1), at(3, 2, 7), at(5, 9, 5)), skippedOf(state));
      assertEquals(player, game.memoryAt(TxFixtures.WORLD, 5, 9, 5));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 3, 2, 7));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 1, 1));
      assertEquals(4, state.written());
    }
  }

  @Test
  void aChunkThatStopsBeingSafeFailsTheTransactionAndRestoresTheEarlierBatches() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);

      // The chunk of the second unit loses a neighbor's saved record.
      game.chunk(TxFixtures.WORLD, 3, 2, ChunkRecord.ABSENT);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(2, 2))), failureOf(state).places());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertQuiet(mod);
    }
  }

  /// A broken invariant is a failure, and what was written is restored.
  @Test
  void aBrokenInvariantInAStepFailsTheTransactionWithFaultAndRestoresWhatWasWritten() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(2, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(3, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      game.tick();

      // The game refuses the first write of the batch, which has begun by then.
      game.failNextWrite();

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertTrue(failureOf(state).message().startsWith("An invariant of the mod broke"));
      assertEquals(0, state.written());
      for (long x = 1; x <= 3; x++) {
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, x, 5, 5));
      }
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }
}
