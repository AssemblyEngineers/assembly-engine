package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.batchSizes;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.chunk;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.writtenPositions;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.assertQuiet;
import static org.assemblyengine.sync.core.TransactionTestSupport.ended;
import static org.assemblyengine.sync.core.TransactionTestSupport.failureOf;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins chunk retention, neighbor loading and release cleanup during transaction execution.
class TransactionChunkRetentionTest {
  private static final long FIVE_MS = 5_000_000L;

  /// The entities of a chunk are loaded before its cells change.
  @Test
  void nothingIsWrittenInAChunkUntilItsEntitiesAreLoadedAndItStaysRetainedMeanwhile() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).slowEntities(0, 0, 3);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      // The first tick starts and checks, the second retains the cell's reach, chunks -1 and 0 in
      // x and z, and the entities of chunk 0 load three ticks after that.
      game.tick();
      game.tick();
      assertEquals(4, game.retainedNow());
      game.tick();
      game.tick();
      assertEquals(List.of(), game.writes());
      assertEquals(4, game.retainedNow());

      runToEnd(mod);

      assertEquals(List.of(at(1, 5, 5)), writtenPositions(game));
      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertQuiet(mod);
    }
  }

  /// A unit that waits for its entities starts the next batch.
  @Test
  void aUnitWhoseEntitiesAreNotLoadedStartsTheNextBatchAndEarlierUnitsAreNotHeldBack()
      throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT))));
    var game = worldFor(request).slowEntities(2, 2, 3);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(List.of(1, 1), batchSizes(mod, KEY));
      assertEquals(List.of(at(1, 5, 5), at(33, 5, 33)), writtenPositions(game));
      assertQuiet(mod);
    }
  }

  /// The chunks of the units a batch can reach are retained together, so their entities load while
  /// the earlier units are written and a row of cells that crosses chunks is one batch, not one
  /// batch per chunk with a wait each. The game loads entities only after a chunk is retained, and
  /// drops that when the chunk is released, so a batch that ended at every chunk change would wait
  /// for every chunk again.
  @Test
  void theChunksOfTheUnitsABatchCanReachAreRetainedTogetherSoARowAcrossChunksIsOneBatch()
      throws IOException {
    var units = new ArrayList<List<Cell>>();
    for (int z = 1; z <= 2; z++) {
      for (int cx = 0; cx < 4; cx++) {
        units.add(unit(TxFixtures.over(16 * cx + 1, 5, z, TxFixtures.DIRT)));
      }
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request);
    for (int cx = 0; cx < 4; cx++) {
      game.slowEntities(cx, 0, 1);
    }
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(List.of(8), batchSizes(mod, KEY));
      assertEquals(8, mod.state(KEY).written());
      assertQuiet(mod);
    }
  }

  /// A chunk the next batch reaches stays retained when a batch is confirmed, so it is not loaded
  /// again.
  @Test
  void aChunkTheNextBatchReachesStaysRetainedWhenABatchIsConfirmed() throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                TxFixtures.grid(0, 1400),
                TxFixtures.grid(1400, 1400),
                TxFixtures.grid(2800, 1400)));
    int[] retains = {0};
    var game = worldFor(request).full(TxFixtures.WORLD, -2, -2, 5, 5).onRetain(() -> retains[0]++);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      // 1400 and 1400 fit one batch and the third unit starts the next. The 16 chunks of x and z
      // from 0 to 63 are retained once for the check, with the 16 around them that hold a side
      // neighbor of a cell at the grid's edge, and the 36 of the reach, chunks -1
      // to 4, once for the writing, not again for the second batch.
      assertEquals(List.of(2800, 1400), batchSizes(mod, KEY));
      assertEquals(16 + 16 + 36, retains[0]);
      assertQuiet(mod);
    }
  }

  /// A chunk that stops being safe after the check is never retained ahead, so the unit that needs
  /// it fails the transaction in its turn instead of the game being asked to load it, which could
  /// generate terrain.
  @Test
  void aChunkThatLeavesTheRecordsAfterTheCheckIsNotRetainedAheadAndFailsItsUnit() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks.
      game.tick();

      game.chunk(TxFixtures.WORLD, 2, 2, ChunkRecord.ABSENT);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(2, 2))), failureOf(state).places());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertQuiet(mod);
    }
  }

  /// A chunk whose neighbor stops being full after the check is not retained ahead either, since
  /// the game would load it beside an unsafe chunk. The check and the restoration retain the cells'
  /// chunks only, as no changed cell here has a side neighbor in another chunk.
  @Test
  void aChunkWhoseNeighborLeavesTheRecordsAfterTheCheckIsNotRetainedAhead() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();

      game.chunk(TxFixtures.WORLD, 3, 2, ChunkRecord.ABSENT);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failureOf(state).code());
      assertEquals(List.of(new Place.InChunk(new ChunkPos(2, 2))), failureOf(state).places());
      // The check retained both cells' chunks. The writing retained ahead the two chunks of the
      // second cell's reach that are not beside (3,2), then the first cell's chunk and the rest of
      // its reach, ascending by z and then x. The restoration retained the first chunk again. The
      // second cell's chunk and (2,1), both beside (3,2), are never retained for the writing.
      assertEquals(
          List.of(
              chunk(0, 0),
              chunk(2, 2),
              chunk(1, 1),
              chunk(1, 2),
              chunk(0, 0),
              chunk(-1, -1),
              chunk(0, -1),
              chunk(-1, 0),
              chunk(0, 0)),
          game.retains());
      assertQuiet(mod);
    }
  }

  /// A tick that has spent its 20 ms does not go on to load more chunks ahead, each of which would
  /// be checked and loaded before the unit that needs it.
  @Test
  void aTickThatHasSpentTwentyMillisecondsRetainsNoMoreChunksAhead() {
    var units = new ArrayList<List<Cell>>();
    for (int cz = 0; cz < 2; cz++) {
      for (int cx = 0; cx < 4; cx++) {
        units.add(unit(TxFixtures.over(16 * cx + 1, 5, 16 * cz + 1, TxFixtures.DIRT)));
      }
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    int[] retains = {0};
    var game = worldFor(request).nanosPerReading(FIVE_MS).onRetain(() -> retains[0]++);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      var perTick = new ArrayList<Integer>();
      int[] seen = {0};

      game.tickUntil(() -> {
        perTick.add(retains[0] - seen[0]);
        seen[0] = retains[0];
        return ended(mod.state(KEY));
      });

      // The eight cells reach 15 chunks, -1 to 3 in x and -1 to 1 in z. A tick retains three
      // ahead, before the fourth reading 5 ms apart reaches 20 ms, and the reach of the unit it
      // writes first, four chunks, never all fifteen.
      assertEquals(3 + 4, perTick.stream().mapToInt(Integer::intValue).max().orElseThrow());
      assertEquals(8, mod.state(KEY).written());
      assertQuiet(mod);
    }
  }

  /// A batch that changes nothing, because its units already hold their writes, still lets go of
  /// its chunks.
  @Test
  void aBatchThatChangesNothingReleasesItsChunks() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.cell(17, 5, 5, TxFixtures.STONE, TxFixtures.STONE))));
    var game = worldFor(request).slowEntities(1, 0, 3);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(List.of(at(1, 5, 5)), writtenPositions(game));
      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertQuiet(mod);
    }
  }

  /// A batch that changes nothing lets go of the chunks behind it only. The chunk of the unit that
  /// waits for its entities is retained ahead and stays retained, so its entities keep loading.
  @Test
  void aBatchThatChangesNothingKeepsTheChunkTheNextBatchReaches() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.cell(1, 5, 5, TxFixtures.STONE, TxFixtures.STONE)),
                unit(TxFixtures.over(17, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).slowEntities(1, 0, 3);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks.
      game.tick();

      // The second tick writes nothing in chunk 0 and finds the entities of chunk 1 not loaded.
      // Of the first cell's reach, chunks -1 and 0 in x and -1 and 0 in z, it lets go of the ones
      // the second's, 0 and 1 in x, does not hold.
      game.tick();

      assertEquals(List.of(), game.writes());
      assertEquals(4, game.retainedNow());

      runToEnd(mod);

      assertEquals(List.of(at(17, 5, 5)), writtenPositions(game));
      assertQuiet(mod);
    }
  }

  @Test
  void aTransactionRetainsAtMost1024ChunksAtOnce() {
    var cells = new ArrayList<List<Cell>>();
    for (int i = 0; i < 1500; i++) {
      cells.add(unit(TxFixtures.over(16L * (i % 38) + 1, 5, 16L * (i / 38) + 1, TxFixtures.DIRT)));
    }
    TransactionRequest request = TxFixtures.request(KEY, cells);
    var game = worldFor(request);
    game.full(TxFixtures.WORLD, -2, -2, 40, 40);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertEquals(1500, mod.state(KEY).written());
      assertTrue(game.mostRetained() <= 1024, "retained at once: " + game.mostRetained());
      assertTrue(game.mostRetained() > 500, "the test spans many chunks: " + game.mostRetained());
      assertQuiet(mod);
    }
  }

  /// The release that makes room in the check, when the next unit would take the held chunks past
  /// 1,024, keeps a chunk held until the game released it. A release that throws on the second
  /// chunk fails the transaction with `fault`, and the restoration releases the chunks the release
  /// did not reach.
  @Test
  void aReleaseThatThrowsWhenTheCheckMakesRoomStillReleasesEveryChunk() {
    var units = new ArrayList<List<Cell>>();
    for (int i = 0; i < 1500; i++) {
      units.add(unit(TxFixtures.over(16L * (i % 38) + 1, 5, 16L * (i / 38) + 1, TxFixtures.DIRT)));
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request).full(TxFixtures.WORLD, -2, -2, 40, 40);
    game.failCalls("release", IllegalStateException::new, 2);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertEquals(0, state.written());
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }

  /// A unit whose reach cannot be retained within the limit is refused, so no chunk is retained and
  /// nothing is written.
  @Test
  void aUnitThatSpansMoreThan1024ChunksIsRefusedBeforeAnythingIsWritten() {
    var spread = new ArrayList<Cell>();
    for (int i = 0; i < 1025; i++) {
      spread.add(TxFixtures.over(16L * (i % 38) + 1, 5, 16L * (i / 38) + 1, TxFixtures.DIRT));
    }
    TransactionRequest request = TxFixtures.request(KEY, List.of(spread));
    var game = worldFor(request);
    game.full(TxFixtures.WORLD, -2, -2, 40, 40);
    try (var mod = Harness.over(game)) {
      Reply refused = mod.post(request);
      game.tick();
      game.tick();

      assertEquals(
          RefusalCode.TOO_MANY_CHUNKS, Fixtures.refusal(refused, Route.CREATE_TRANSACTION).code());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
      assertEquals(List.of(), game.writes());
      assertEquals(0, game.mostRetained());
      assertQuiet(mod);
    }
  }

  // The reach.

  /// The limit of 1,024 retained chunks counts a unit's neighbor chunks, not only the chunks of its
  /// cells. The first unit reaches 6 chunks and each after it 4 chunks no other unit reaches, of
  /// which one holds its cell, so 255 units retain 1,022 chunks and the next would take them to
  /// 1,026: the batch ends before it.
  @Test
  void aBatchEndsBeforeAUnitWhoseNeighborChunksWouldTakeTheRetainedChunksPast1024()
      throws IOException {
    var units = new ArrayList<List<Cell>>();
    units.add(
        unit(TxFixtures.over(1, 5, 8, TxFixtures.DIRT), TxFixtures.over(8, 5, 8, TxFixtures.DIRT)));
    for (int i = 0; i < 299; i++) {
      long cx = 2 + 2L * (i % 20);
      long cz = 2L * (i / 20);
      units.add(unit(TxFixtures.over(16 * cx + 8, 5, 16 * cz + 8, TxFixtures.DIRT)));
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request).full(TxFixtures.WORLD, -2, -2, 43, 43);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertEquals(301, mod.state(KEY).written());
      assertEquals(1022, game.mostRetained());
      assertEquals(List.of(256, 45), batchSizes(mod, KEY));
      assertQuiet(mod);
    }
  }

  /// Before a unit is written, the neighbor chunks an entity could reach its cells from are
  /// retained after its cells' chunks, ascending by z and then x, and nothing is written until
  /// their entities are loaded too. The check retains the cell's chunk only, which holds each of
  /// its side neighbors.
  @Test
  void theNeighborChunksOfAUnitAreRetainedAndTheirEntitiesLoadedBeforeItIsWritten() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).slowEntities(-1, -1, 3);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      // The first tick starts and checks, the second retains the reach, and the entities of the
      // neighbor (-1,-1) load three ticks after that.
      game.tick();
      game.tick();
      game.tick();
      game.tick();
      assertEquals(List.of(), game.writes());
      assertEquals(4, game.retainedNow());

      runToEnd(mod);

      assertEquals(List.of(at(1, 5, 5)), writtenPositions(game));
      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
      assertEquals(
          List.of(chunk(0, 0), chunk(0, 0), chunk(-1, -1), chunk(0, -1), chunk(-1, 0)),
          game.retains());
      assertQuiet(mod);
    }
  }

  /// One unit that spans chunks 0, 1 and 2, every cell writing dirt over stone.
  private static TransactionRequest threeChunksInOneUnit() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                TxFixtures.over(1, 5, 5, TxFixtures.DIRT),
                TxFixtures.over(17, 5, 5, TxFixtures.DIRT),
                TxFixtures.over(33, 5, 5, TxFixtures.DIRT))));
  }

  /// A release that throws on the second chunk of a confirmed batch fails the transaction with
  /// `fault`, and the chunk it was releasing and the ones after it are released by the restoration,
  /// so none stays retained.
  @Test
  void aReleaseThatThrowsOnTheSecondChunkOfAConfirmedBatchStillReleasesEveryChunk()
      throws Exception {
    TransactionRequest request = threeChunksInOneUnit();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tick();

      mod.flush.holdNext();
      game.tick();
      mod.flush.awaitHeld();
      game.failCalls("release", () -> new IllegalStateException("no such ticket"), 2);
      mod.flush.release();

      game.tickAfterConfirmation();
      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertEquals(3, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 17, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 33, 5, 5));
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }

  /// The same for the release that ends the check, whose chunks are held for the restoration to
  /// release when one release throws.
  @Test
  void aReleaseThatThrowsOnTheSecondChunkAtTheEndOfTheCheckStillReleasesEveryChunk() {
    TransactionRequest request = threeChunksInOneUnit();
    var game = worldFor(request).failCalls("release", IllegalStateException::new, 2);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertEquals(0, state.written());
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }

  /// The same for the release of a batch that changed nothing.
  @Test
  void aReleaseThatThrowsOnTheSecondChunkOfABatchThatChangedNothingStillReleasesEveryChunk() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.STONE, TxFixtures.STONE),
                    TxFixtures.cell(17, 5, 5, TxFixtures.STONE, TxFixtures.STONE),
                    TxFixtures.cell(33, 5, 5, TxFixtures.STONE, TxFixtures.STONE))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The first tick starts and checks.
      game.tick();
      game.failCalls("release", IllegalStateException::new, 2);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failureOf(state).code());
      assertFalse(game.shutDownRequested());
      assertQuiet(mod);
    }
  }
}
