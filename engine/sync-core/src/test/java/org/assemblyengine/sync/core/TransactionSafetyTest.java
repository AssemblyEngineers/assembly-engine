package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.chunk;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.skippedOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.TWENTY_MS;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.failureOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins safety checks, expectation matching, and the diagnostic places they report.
class TransactionSafetyTest {
  private static List<Place> inChunks(ChunkPos... chunks) {
    var places = new ArrayList<Place>();
    for (ChunkPos chunk : chunks) {
      places.add(new Place.InChunk(chunk));
    }
    return places;
  }

  @Test
  void anUnsafeNeighborFailsTheTransactionWithNeighborUnavailableAscendingByZThenX() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(8, 5, 3 * 16 + 8, TxFixtures.DIRT),
                    TxFixtures.over(3 * 16 + 8, 5, 8, TxFixtures.DIRT))));
    var game = worldFor(request).undecodable(3, 1);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.NEIGHBOR_UNAVAILABLE, failureOf(state).code());
      assertEquals(
          inChunks(chunk(4, 0), chunk(3, 1), chunk(4, 1), chunk(0, 4), chunk(1, 4)),
          failureOf(state).places());
      assertEquals(List.of(), game.writes());
      // Only the check retained anything: the cells' chunks.
      assertEquals(List.of(chunk(0, 3), chunk(3, 0)), game.retains());
      assertQuiet(mod);
    }
  }

  /// A chunk of the unit's cells that stopped being safe fails the transaction with
  /// `chunk_unavailable` even when a neighbor chunk is not safe either.
  @Test
  void aChunkOfTheCellsThatIsNotSafeComesBeforeANeighborThatIsNot() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(3 * 16 + 8, 5, 8, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks. Chunk (3,0) then loses a neighbor, and its neighbor
      // chunks (4,0) and (4,1) are `unsafe` throughout.
      game.tick();

      game.chunk(TxFixtures.WORLD, 2, -1, ChunkRecord.ABSENT);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(inChunks(chunk(3, 0)), failureOf(state).places());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }

  /// A neighbor chunk that is not safe fails the transaction with `neighbor_unavailable` even when
  /// a cell no longer holds its `expect` and its entities would have nowhere to go.
  @Test
  void aNeighborThatIsNotSafeComesBeforeACellThatNoLongerHoldsItsExpect() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(3 * 16 + 8, 5, 8, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(at(3 * 16 + 8, 5, 8));
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks; a player then changes the cell.
      game.tick();

      game.change(TxFixtures.WORLD, 3 * 16 + 8, 5, 8, TxFixtures.grass("false"));

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.NEIGHBOR_UNAVAILABLE, failureOf(state).code());
      assertEquals(inChunks(chunk(4, 0), chunk(4, 1)), failureOf(state).places());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }

  /// A cell that no longer holds its `expect` fails the transaction with `expectation_failed` even
  /// when the entities of a cell would have nowhere to go.
  @Test
  void aCellThatNoLongerHoldsItsExpectComesBeforeAnEntityWithNowhereToGo() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(at(1, 5, 5));
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks; a player then changes the second cell.
      game.tick();

      game.change(TxFixtures.WORLD, 2, 5, 5, TxFixtures.grass("false"));

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failureOf(state).code());
      assertEquals(List.of(new Place.AtCell(at(2, 5, 5))), failureOf(state).places());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }

  /// The chunks of a unit's cells that stopped being safe are the places, in the order the unit
  /// first names them.
  @Test
  void theChunksOfTheCellsThatStoppedBeingSafeAreListedInTheOrderTheUnitNamesThem() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT),
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(16 + 1, 5, 16 + 1, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks. Chunk (2,1) is then lost, beside (2,2) and (1,1) but not
      // (0,0).
      game.tick();

      game.chunk(TxFixtures.WORLD, 2, 1, ChunkRecord.ABSENT);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(inChunks(chunk(2, 2), chunk(1, 1)), failureOf(state).places());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }

  // Checks of the cells.

  @Test
  void everyCellIsCheckedAgainstItsExpectationBeforeTheFirstWrite() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(
                    TxFixtures.over(2, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(3, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(4, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    game.change(TxFixtures.WORLD, 2, 5, 5, TxFixtures.AIR);
    game.change(TxFixtures.WORLD, 4, 5, 5, TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      Failure failure = failureOf(state);
      assertEquals(FailureCode.EXPECTATION_FAILED, failure.code());
      assertEquals(
          List.of(new Place.AtCell(at(2, 5, 5)), new Place.AtCell(at(4, 5, 5))), failure.places());
      assertEquals(List.of(), game.writes());
      assertEquals(0, state.written());
      assertEquals(List.of(), skippedOf(state));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertQuiet(mod);
    }
  }

  /// The failure lists the cells of every unit that does not hold, as a refusal lists its places,
  /// though the units are checked over several ticks.
  @Test
  void theCheckListsTheMismatchingCellsOfEveryUnitNotOnlyTheFirst() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(4, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).nanosPerReading(TWENTY_MS);
    game.change(TxFixtures.WORLD, 1, 5, 5, TxFixtures.AIR);
    game.change(TxFixtures.WORLD, 3, 5, 5, TxFixtures.AIR);
    game.change(TxFixtures.WORLD, 4, 5, 5, TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      Failure failure = failureOf(mod.state(KEY));
      assertEquals(FailureCode.EXPECTATION_FAILED, failure.code());
      assertEquals(
          List.of(
              new Place.AtCell(at(1, 5, 5)),
              new Place.AtCell(at(3, 5, 5)),
              new Place.AtCell(at(4, 5, 5))),
          failure.places());
      assertEquals(0, failure.unlisted());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }

  /// Only the first 64 places are listed, and the rest are counted.
  @Test
  void theCheckListsTheFirst64MismatchingCellsAndCountsTheRest() {
    // Seventy cells in one chunk, ten to a row.
    var units = new ArrayList<List<Cell>>();
    for (int i = 0; i < 70; i++) {
      units.add(unit(TxFixtures.over(1 + i % 10, 5, 1 + i / 10, TxFixtures.DIRT)));
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request);
    for (int i = 0; i < 70; i++) {
      game.change(TxFixtures.WORLD, 1 + i % 10, 5, 1 + i / 10, TxFixtures.AIR);
    }
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      Failure failure = failureOf(mod.state(KEY));
      assertEquals(FailureCode.EXPECTATION_FAILED, failure.code());
      assertEquals(64, failure.places().size());
      assertEquals(new Place.AtCell(at(1, 5, 1)), failure.places().get(0));
      assertEquals(new Place.AtCell(at(4, 5, 7)), failure.places().get(63));
      assertEquals(6, failure.unlisted());
    }
  }

  @Test
  void aCellIsMatchedToItsExpectationByEqualityNotByTheSameBytes() {
    var masks = Map.of("minecraft:oak_stairs", TxFixtures.masking("facing"));
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(
                    TxFixtures.cell(
                        1, 5, 5, TxFixtures.stairs("north", "bottom"), TxFixtures.STONE))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.stairs("west", "bottom"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  @Test
  void aChunkThatIsNotSafeWhenTheRunStartsFailsItBeforeAnythingIsWritten() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.undecodable(0, 0);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(List.of(), game.writes());
      assertQuiet(mod);
    }
  }
}
