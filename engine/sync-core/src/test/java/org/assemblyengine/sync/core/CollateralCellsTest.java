package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.TWENTY_MS;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.stream.IntStream;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins the collateral cells of a batch: the cells the game changes in the same call as one of the
/// batch's writes, such as a lever or a torch a shape update removes when the block it stands on
/// goes, a write the game throws from included. It also pins a cell the batch wrote that the game
/// sets again so in its own write or in a later write of the batch. The fake game makes such a
/// change whenever the core writes a given content to a given cell, and leaves the cell's chunk to
/// the core. For item drops this pins what the core asks of the game; `CellAccessTest` of the
/// 1.20.1 binding pins that the game drops nothing then, and `SyncLifecycleTest` that it already
/// does so while a start restores.
class CollateralCellsTest {
  private static final Content LEVER =
      new Content.Plain(
          "minecraft:lever", Map.of("face", "floor", "facing", "north", "powered", "false"));
  private static final Content TORCH = new Content.Plain("minecraft:torch", Map.of());

  private static Progress.Failed failedOf(TransactionState state) {
    return (Progress.Failed) state.progress();
  }

  /// The writes from the one numbered `from`, counted from 0, as a cell, what was written there and
  /// the drops allowed.
  private static List<FakeGame.Write> writesFrom(FakeGame game, int from) {
    List<FakeGame.Write> writes = game.writes();
    return writes.subList(from, writes.size());
  }

  private static FakeGame.Write write(Position at, Content content, ItemDrops drops) {
    return new FakeGame.Write(TxFixtures.WORLD, at, content, drops);
  }

  /// The batches a transaction journaled, in order.
  private static List<JournalLines.BatchLine> batches(Harness mod) throws IOException {
    String file = JournalLines.fileOf(Harness.idOf(KEY));
    var batches = new ArrayList<JournalLines.BatchLine>();
    try (var journal = new Journal(mod.game.journalDirectory(), Journal::force)) {
      List<Journal.Span> spans = journal.scan(file);
      for (Journal.Span span : spans.subList(1, spans.size())) {
        batches.add(JournalLines.batchOf(journal.read(file, span)));
      }
    }
    return batches;
  }

  /// Two cells whose removal makes the game remove what stands on them, a lever on one and a torch
  /// on the other, and a later batch that fails because someone changed its cell.
  private static TransactionRequest twoSupportsAndAFailingBatch() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                TxFixtures.over(1, 5, 5, TxFixtures.AIR), TxFixtures.over(3, 5, 5, TxFixtures.AIR)),
            unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
  }

  /// A world for [#twoSupportsAndAFailingBatch], one batch per unit: a lever on (1,5,5) and a torch
  /// on (3,5,5), each removed when its support is.
  private static FakeGame leverAndTorch(TransactionRequest request) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request)
        .nanosPerReading(TWENTY_MS)
        .cell(TxFixtures.WORLD, 1, 6, 5, LEVER)
        .cell(TxFixtures.WORLD, 3, 6, 5, TORCH)
        .reacts(at(1, 5, 5), TxFixtures.AIR, at(1, 6, 5), TxFixtures.AIR)
        .reacts(at(3, 5, 5), TxFixtures.AIR, at(3, 6, 5), TxFixtures.AIR);
  }

  /// A journaled batch is restored with its collateral cells, after its own cells and in the order
  /// the game removed them, with no item drops though the setting allows them, and `written` never
  /// counts them.
  @Test
  void aFailedTransactionPutsBackTheBlocksTheGameRemovedWhenTheirSupportWent() throws IOException {
    TransactionRequest request = twoSupportsAndAFailingBatch();
    var game = leverAndTorch(request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      // The two cells the unit changed, not the two the game removed.
      assertEquals(2, mod.state(KEY).written());
      int writesBefore = game.writes().size();

      // Failing the next batch is what starts the restoration.
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failedOf(state).failure().code());
      assertEquals(2, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TORCH, game.memoryAt(TxFixtures.WORLD, 3, 6, 5));
      // The transaction's writes could drop items; the restoration's never do. The unit's cells go
      // back last first, then the lever and the torch in the order the game removed them, so the
      // order of the collateral cells is not the reverse the unit's cells take.
      assertEquals(ItemDrops.HOLD, game.writes().get(0).drops());
      assertEquals(
          List.of(
              write(at(3, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(1, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(1, 6, 5), LEVER, ItemDrops.SUPPRESS),
              write(at(3, 6, 5), TORCH, ItemDrops.SUPPRESS)),
          writesFrom(game, writesBefore));
      // The line holds the unit's cells first and the collateral cells after.
      assertEquals(
          new JournalLines.BatchLine(
              List.of(
                  new CellChange(at(1, 5, 5), TxFixtures.STONE, TxFixtures.AIR),
                  new CellChange(at(3, 5, 5), TxFixtures.STONE, TxFixtures.AIR)),
              List.of(
                  new CellChange(at(1, 6, 5), LEVER, TxFixtures.AIR),
                  new CellChange(at(3, 6, 5), TORCH, TxFixtures.AIR))),
          batches(mod).get(0));
    }
  }

  /// The batch in flight, which is not journaled, is restored from memory with its collateral
  /// cells. The second unit expects the stairs the first unit's write made the game remove, so its
  /// check in the tick of the batch fails.
  @Test
  void aBatchThatFailsInFlightPutsBackTheStairsItsFirstUnitMadeTheGameRemove() {
    Content stairs = TxFixtures.stairs("north", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.cell(1, 6, 5, stairs, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .reacts(at(1, 5, 5), TxFixtures.AIR, at(1, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failedOf(state).failure().code());
      assertEquals(List.of(new Place.AtCell(at(1, 6, 5))), failedOf(state).failure().places());
      assertEquals(0, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(stairs, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// A collateral cell someone changed since the game removed its block is skipped and reported,
  /// and one that holds what it held before the batch is left alone.
  @Test
  void restoringSkipsACollateralCellSomeoneElseChangedAndLeavesOneThatHoldsWhatItHeld() {
    TransactionRequest request = twoSupportsAndAFailingBatch();
    var game = leverAndTorch(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);

      game.change(TxFixtures.WORLD, 1, 6, 5, TxFixtures.DIRT);
      game.change(TxFixtures.WORLD, 3, 6, 5, TORCH);
      int writesBefore = game.writes().size();
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(List.of(at(1, 6, 5)), failedOf(state).skipped());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TORCH, game.memoryAt(TxFixtures.WORLD, 3, 6, 5));
      assertEquals(
          List.of(
              write(at(3, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(1, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS)),
          writesFrom(game, writesBefore));
    }
  }

  /// What the game left in a collateral cell is taken when the batch stops being written, once. So
  /// when someone puts dirt where the game removed a lever while the batch's flush is under way,
  /// and the flush then fails, the restoration finds the dirt, skips the cell and reports it,
  /// rather than writing the lever over it.
  @Test
  void aCollateralCellSomeoneChangesWhileItsBatchFlushesIsSkippedWhenTheFlushFails()
      throws Exception {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(15, 5, 5, TxFixtures.AIR))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .cell(TxFixtures.WORLD, 16, 6, 5, LEVER)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(16, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      mod.flush.holdNext();
      mod.flush.failNext();
      game.tickUntil(() -> !game.writes().isEmpty());
      mod.flush.awaitHeld();

      game.change(TxFixtures.WORLD, 16, 6, 5, TxFixtures.DIRT);
      mod.flush.release();

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 15, 5, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 16, 6, 5));
      assertEquals(List.of(at(16, 6, 5)), failedOf(state).skipped());
    }
  }

  /// A lever in the neighbor chunk the reach holds is fenced with the batch and put back, and the
  /// restoration retains its chunk. A cell the game changes outside the reach, and one it changes
  /// and changes back, are not collateral cells: neither is fenced, journaled or restored.
  @Test
  void aCollateralCellInANeighborChunkIsFencedUntilTheFlushAndRestoredFromThere() throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(15, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.over(2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .nanosPerReading(TWENTY_MS)
            .cell(TxFixtures.WORLD, 16, 6, 5, LEVER)
            .cell(TxFixtures.WORLD, 40, 6, 5, LEVER)
            .cell(TxFixtures.WORLD, 14, 6, 5, TORCH)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(16, 6, 5), TxFixtures.AIR)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(40, 6, 5), TxFixtures.AIR)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(14, 6, 5), TxFixtures.AIR)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(14, 6, 5), TORCH);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      mod.flush.holdNext();
      game.tickUntil(() -> !game.writes().isEmpty());
      mod.flush.awaitHeld();

      // The lever's chunk (1,0) is fenced until the flush is confirmed; (2,0), outside the reach of
      // x 15, is not.
      assertTrue(mod.transactions.fence.holds(TxFixtures.WORLD, 1, 0));
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 2, 0));
      game.save(mod.transactions.fence);
      assertEquals(LEVER, game.diskAt(TxFixtures.WORLD, 16, 6, 5));
      assertEquals(TxFixtures.AIR, game.diskAt(TxFixtures.WORLD, 40, 6, 5));

      mod.flush.release();
      game.tickAfterConfirmation();

      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 1, 0));
      game.save(mod.transactions.fence);
      assertEquals(TxFixtures.AIR, game.diskAt(TxFixtures.WORLD, 16, 6, 5));
      assertEquals(
          List.of(new CellChange(at(16, 6, 5), LEVER, TxFixtures.AIR)),
          batches(mod).get(0).collateral());

      game.change(TxFixtures.WORLD, 2 * 16 + 1, 5, 2 * 16 + 1, TxFixtures.AIR);
      runToEnd(mod);

      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 16, 6, 5));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 40, 6, 5));
      assertEquals(TORCH, game.memoryAt(TxFixtures.WORLD, 14, 6, 5));
      // The restoration of the first batch is the last to retain chunks: that of its cell, then
      // that of its lever.
      List<ChunkPos> retains = game.retains();
      assertEquals(
          List.of(new ChunkPos(0, 0), new ChunkPos(1, 0)),
          retains.subList(retains.size() - 2, retains.size()));
      assertEquals(0, game.retainedNow());
    }
  }

  /// What a block that throws from its neighbor update throws in a game: no exception the mod
  /// expects of itself, so the server shuts down instead of failing the transaction.
  private static final class GameFault extends RuntimeException {
    private static final long serialVersionUID = 1L;

    GameFault() {
      super("a block threw from its neighbor update");
    }
  }

  /// One unit that takes the stone at (15,5,5) away, and a world where the game removes the lever
  /// on it in the neighbor chunk (1,0) and then throws what `fault` makes, from inside the same
  /// write.
  private static FakeGame throwingAfterTheLeverGoes(
      TransactionRequest request, Supplier<RuntimeException> fault) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request)
        .cell(TxFixtures.WORLD, 16, 6, 5, LEVER)
        .reacts(at(15, 5, 5), TxFixtures.AIR, at(16, 6, 5), TxFixtures.AIR)
        .breaksAfterReacting(at(15, 5, 5), TxFixtures.AIR, fault);
  }

  /// When the game throws a broken invariant from inside a write after a shape update removed a
  /// lever, the transaction fails with `fault`, and the restoration puts the lever back after the
  /// stone, as it would after a write that returned.
  @Test
  void aWriteTheGameThrowsFromAfterRemovingALeverPutsTheLeverBack() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(15, 5, 5, TxFixtures.AIR))));
    var game =
        throwingAfterTheLeverGoes(
            request, () -> new IllegalStateException("a block threw from its neighbor update"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 15, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 16, 6, 5));
      assertEquals(
          List.of(
              write(at(15, 5, 5), TxFixtures.AIR, ItemDrops.SUPPRESS),
              write(at(15, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(16, 6, 5), LEVER, ItemDrops.SUPPRESS)),
          game.writes());
      assertEquals(0, game.retainedNow());
    }
  }

  /// When the game throws from inside a write what shuts the server down, the chunk (1,0) of the
  /// lever it removed first is fenced as the stone's is, so a save keeps the lever on disk, and
  /// after the restart the world holds the stone and the lever again.
  @Test
  void aWriteTheGameThrowsFromKeepsTheChunkOfTheLeverItRemovedOffDisk() throws IOException {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(15, 5, 5, TxFixtures.AIR))));
    var game = throwingAfterTheLeverGoes(request, GameFault::new);
    var first = Harness.over(game);
    first.post(request);
    for (int tick = 0; tick < 2000 && !game.shutDownRequested(); tick++) {
      try {
        game.tick();
      } catch (GameFault e) {
        // The game logs a task that throws and goes on, as the server does.
      }
    }
    assertTrue(game.shutDownRequested());
    assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 16, 6, 5));
    assertTrue(first.transactions.fence.holds(TxFixtures.WORLD, 1, 0));

    game.save(first.transactions.fence);

    assertEquals(LEVER, game.diskAt(TxFixtures.WORLD, 16, 6, 5));
    assertEquals(TxFixtures.STONE, game.diskAt(TxFixtures.WORLD, 15, 5, 5));
    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = second.state(KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 15, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 16, 6, 5));
    }
  }

  /// A cell the game changed and a later unit of the same batch then writes is one the batch
  /// changed, and goes back to what it held before the batch, not to what the game left in it. The
  /// game turns the stairs, which the mask lets the second unit still expect.
  @Test
  void aCellTheGameChangedBeforeAUnitWroteItGoesBackToWhatItHeldBeforeTheBatch()
      throws IOException {
    var masks = Map.of("minecraft:oak_stairs", TxFixtures.masking("facing"));
    Content north = TxFixtures.stairs("north", "bottom");
    Content south = TxFixtures.stairs("south", "bottom");
    // The first two units are one batch. The third holds 4,095 cells, so it is a batch of its own
    // (a batch holds at most 4,096 cells), which fails. Its cells at x 63 have side neighbors in
    // chunk 4, which the check retains, so the chunks to 5 are full and chunk 4 is safe to load.
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.cell(1, 6, 5, north, TxFixtures.DIRT)),
                TxFixtures.grid(0, 4095)));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .full(TxFixtures.WORLD, -2, -2, 5, 5)
            .reacts(at(1, 5, 5), TxFixtures.AIR, at(1, 6, 5), south);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);

      game.change(TxFixtures.WORLD, 0, 1, 0, TxFixtures.AIR);

      runToEnd(mod);

      assertEquals(north, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(2, mod.state(KEY).written());
      JournalLines.BatchLine first = batches(mod).get(0);
      assertEquals(new CellChange(at(1, 6, 5), north, TxFixtures.DIRT), first.changes().get(1));
      assertEquals(List.of(), first.collateral());
    }
  }

  /// A cell the game changes in two writes of one batch goes back to what it held before the
  /// batch's first write, not to what the first of the two left in it. The game turns the stairs
  /// when one support goes and removes them when the other does.
  @Test
  void aCellTheGameChangedInTwoWritesOfABatchGoesBackToWhatItHeldBeforeTheBatch()
      throws IOException {
    Content north = TxFixtures.stairs("north", "bottom");
    Content south = TxFixtures.stairs("south", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 5, 5, TxFixtures.AIR),
                    TxFixtures.over(2, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .nanosPerReading(TWENTY_MS)
            .cell(TxFixtures.WORLD, 1, 6, 5, north)
            .reacts(at(1, 5, 5), TxFixtures.AIR, at(1, 6, 5), south)
            .reacts(at(2, 5, 5), TxFixtures.AIR, at(1, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      assertEquals(List.of(), failedOf(mod.state(KEY)).skipped());
      assertEquals(north, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(
          List.of(new CellChange(at(1, 6, 5), north, TxFixtures.AIR)),
          batches(mod).get(0).collateral());
    }
  }

  /// A batch line holds its collateral cells after the unit of the cells the batch's units changed,
  /// in units of at most 4,096 cells in the order the game changed them, and reads back as the
  /// batch it was written from.
  @Test
  void aBatchLineHoldsItsCollateralCellsInUnitsOfAtMost4096Cells() {
    var collateral = new ArrayList<CellChange>();
    for (int i = 0; i < 4097; i++) {
      collateral.add(
          new CellChange(at(i % 64, 6 + i / 4096, (i / 64) % 64), LEVER, TxFixtures.AIR));
    }
    var batch =
        new JournalLines.BatchLine(
            List.of(new CellChange(at(0, 5, 0), TxFixtures.STONE, TxFixtures.AIR)), collateral);

    byte[] line = JournalLines.batch(KEY, TxFixtures.WORLD, batch);

    assertEquals(
        List.of(1, 4096, 1), JournalLines.accepted(line).units().stream().map(List::size).toList());
    assertEquals(batch, JournalLines.batchOf(line));
  }

  /// A restart restores the collateral cells of a journaled batch and counts only the cells the
  /// units changed.
  @Test
  void aRestartPutsBackTheCollateralCellsAndCountsOnlyTheUnitsCells() throws Exception {
    TransactionRequest request = twoSupportsAndAFailingBatch();
    var game = leverAndTorch(request);
    var first = Harness.over(game);
    first.post(request);
    game.tickUntil(() -> game.writes().size() == 3);
    game.awaitQueued();

    first.flush.holdNext();
    game.tick();
    first.flush.awaitHeld();
    game.save(first.transactions.fence);
    assertEquals(TxFixtures.AIR, game.diskAt(TxFixtures.WORLD, 1, 6, 5));

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = second.state(KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(3, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TORCH, game.memoryAt(TxFixtures.WORLD, 3, 6, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 9, 5, 9));
      assertEquals(0, game.retainedNow());
    }
  }

  /// What the write of a chest leaves in its cell when it throws after it set the block and before
  /// it loaded the payload: the chest without the payload.
  private static final Content CHEST_WITHOUT_PAYLOAD =
      new Content.Plain("minecraft:chest", Map.of("facing", "north"));

  private static final Content CHEST =
      TxFixtures.chest(new TxFixtures.Payload().number("Lock", 1).build());

  /// One unit that writes dirt at (4,5,5) and then a chest at (5,5,5), and a world where the write
  /// of the chest sets the block, throws what `fault` makes before its payload is loaded, and so
  /// leaves the chest without it.
  private static FakeGame throwingBeforeThePayloadLoads(
      TransactionRequest request, Supplier<RuntimeException> fault) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request)
        .breaksHalfwayThrough(at(5, 5, 5), CHEST, CHEST_WITHOUT_PAYLOAD, fault);
  }

  private static TransactionRequest dirtThenAChest() {
    return TxFixtures.request(
        KEY,
        List.of(unit(TxFixtures.over(4, 5, 5, TxFixtures.DIRT), TxFixtures.over(5, 5, 5, CHEST))));
  }

  /// A write the game throws from after it set the block and before it loaded the payload leaves a
  /// cell that holds neither the `write` nor what it held before. Nobody else changed it, so the
  /// restoration puts it back, and lists nothing as skipped.
  @Test
  void aWriteThatThrowsBeforeItsPayloadLoadsIsPutBackToWhatTheCellHeld() {
    TransactionRequest request = dirtThenAChest();
    var game =
        throwingBeforeThePayloadLoads(
            request, () -> new IllegalStateException("a block with a payload has no block entity"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 5, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 4, 5, 5));
      assertEquals(0, game.retainedNow());
      assertFalse(mod.transactions.fence.holds(TxFixtures.WORLD, 0, 0));
    }
  }

  /// For the cell being written, when the throw shuts the server down instead, the chunk of the
  /// half-written cell is fenced as the chunk of any written cell is, so a save keeps the stone on
  /// disk.
  @Test
  void aWriteThatThrowsBeforeItsPayloadLoadsKeepsItsChunkOffDisk() {
    TransactionRequest request = dirtThenAChest();
    var game = throwingBeforeThePayloadLoads(request, GameFault::new);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      for (int tick = 0; tick < 2000 && !game.shutDownRequested(); tick++) {
        try {
          game.tick();
        } catch (GameFault e) {
          // The game logs a task that throws and goes on, as the server does.
        }
      }
      assertTrue(game.shutDownRequested());
      assertEquals(CHEST_WITHOUT_PAYLOAD, game.memoryAt(TxFixtures.WORLD, 5, 5, 5));
      assertTrue(mod.transactions.fence.holds(TxFixtures.WORLD, 0, 0));

      game.save(mod.transactions.fence);

      assertEquals(TxFixtures.STONE, game.diskAt(TxFixtures.WORLD, 5, 5, 5));
    }
  }

  /// One unit that writes dirt at (1,6,5) and then dirt under it at (1,5,5), and a later unit at
  /// (9,5,9) that is a batch of its own.
  private static TransactionRequest dirtThenTheDirtUnderItAndALaterBatch() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                TxFixtures.over(1, 6, 5, TxFixtures.DIRT),
                TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
            unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
  }

  /// A world for [#dirtThenTheDirtUnderItAndALaterBatch], one batch per unit, where the game turns
  /// the dirt the unit wrote to air when the unit then writes the dirt under it. The unit clears
  /// both cells to air first, so the reaction comes in the write that follows.
  private static FakeGame removingTheDirtWhenTheDirtUnderItIsWritten(TransactionRequest request) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request)
        .nanosPerReading(TWENTY_MS)
        .reacts(at(1, 5, 5), TxFixtures.DIRT, at(1, 6, 5), TxFixtures.AIR);
  }

  /// A cell the unit wrote, which the game changed while the unit wrote a later cell of the batch,
  /// counts with what the game left in it as what the batch wrote. So when a later batch fails, the
  /// restoration puts it back to what it held before the batch instead of taking it for a cell
  /// someone else changed, and the journal line says so.
  @Test
  void aUnitCellTheGameChangedWhileALaterCellWasWrittenIsPutBack() throws IOException {
    TransactionRequest request = dirtThenTheDirtUnderItAndALaterBatch();
    var game = removingTheDirtWhenTheDirtUnderItIsWritten(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      int writesBefore = game.writes().size();

      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failedOf(state).failure().code());
      assertEquals(2, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      // The cell the unit's dirt is under goes to air first, lowest cell first, as a unit written
      // through air clears its cells, then both are put back, the last first.
      assertEquals(
          List.of(
              write(at(1, 5, 5), TxFixtures.AIR, ItemDrops.SUPPRESS),
              write(at(1, 6, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(1, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS)),
          writesFrom(game, writesBefore));
      assertEquals(
          new JournalLines.BatchLine(
              List.of(
                  new CellChange(at(1, 5, 5), TxFixtures.STONE, TxFixtures.DIRT),
                  new CellChange(at(1, 6, 5), TxFixtures.STONE, TxFixtures.AIR)),
              List.of()),
          batches(mod).get(0));
    }
  }

  /// A cell the unit wrote that the game changes back to what it held before the batch, in a later
  /// write of the batch, keeps its `write` as what the batch wrote. So the restoration finds it
  /// holding what it held before and leaves it alone, writing nothing there.
  @Test
  void aUnitCellTheGameChangedBackToWhatItHeldKeepsItsWriteAndIsLeftAlone() throws IOException {
    TransactionRequest request = dirtThenTheDirtUnderItAndALaterBatch();
    var game =
        removingTheDirtWhenTheDirtUnderItIsWritten(request)
            .reacts(at(1, 5, 5), TxFixtures.DIRT, at(1, 6, 5), TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 2);
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      int writesBefore = game.writes().size();
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      assertEquals(List.of(), failedOf(mod.state(KEY)).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      // Nothing is written at (1,6,5), which holds what it held before. The cell under it goes to
      // air and back.
      assertEquals(
          List.of(
              write(at(1, 5, 5), TxFixtures.AIR, ItemDrops.SUPPRESS),
              write(at(1, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS)),
          writesFrom(game, writesBefore));
      assertEquals(
          new CellChange(at(1, 6, 5), TxFixtures.STONE, TxFixtures.DIRT),
          batches(mod).get(0).changes().get(1));
    }
  }

  /// At startup, the journal line of a confirmed batch holds what the game left in the cell of the
  /// dirt, so a restart that restores the batch from the line puts the cell back too, from the
  /// saved chunk that holds the air.
  @Test
  void aRestartPutsBackAUnitCellTheGameChangedWhileALaterCellWasWritten() throws Exception {
    TransactionRequest request = dirtThenTheDirtUnderItAndALaterBatch();
    var game = removingTheDirtWhenTheDirtUnderItIsWritten(request);
    var first = Harness.over(game);
    first.post(request);
    // The first unit writes air to its two cells before it writes the dirt, so the
    // write of the second unit is the fifth.
    game.tickUntil(() -> game.writes().size() == 5);
    game.awaitQueued();

    first.flush.holdNext();
    game.tick();
    first.flush.awaitHeld();
    game.save(first.transactions.fence);
    assertEquals(TxFixtures.AIR, game.diskAt(TxFixtures.WORLD, 1, 6, 5));

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = second.state(KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(3, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 9, 5, 9));
      assertEquals(0, game.retainedNow());
    }
  }

  /// When the game turns the dirt the unit wrote to air and then throws from inside the write of
  /// the cell under it, what the game left in the dirt's cell once it threw counts as what the
  /// batch wrote, so the restoration puts both cells back and skips neither.
  @Test
  void aUnitCellTheGameChangedBeforeItThrewFromALaterWriteIsPutBack() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 6, 5, TxFixtures.DIRT),
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .reacts(at(1, 5, 5), TxFixtures.DIRT, at(1, 6, 5), TxFixtures.AIR)
            .breaksAfterReacting(
                at(1, 5, 5),
                TxFixtures.DIRT,
                () -> new IllegalStateException("a block threw from its neighbor update"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(0, game.retainedNow());
    }
  }

  /// What the game left in a cell the unit wrote is taken when the batch stops being written, once.
  /// So when someone puts dirt back where the game removed the unit's dirt while the batch's flush
  /// is under way, and the flush then fails, the restoration finds the cell holding neither what
  /// the batch wrote there, the air, nor what it held before, skips the cell and reports it, rather
  /// than writing stone over it.
  @Test
  void aUnitCellSomeoneChangesWhileItsBatchFlushesIsSkippedWhenTheFlushFails() throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.over(1, 6, 5, TxFixtures.DIRT),
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .reacts(at(1, 5, 5), TxFixtures.DIRT, at(1, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      mod.flush.holdNext();
      mod.flush.failNext();
      game.tickUntil(() -> !game.writes().isEmpty());
      mod.flush.awaitHeld();
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));

      game.change(TxFixtures.WORLD, 1, 6, 5, TxFixtures.DIRT);
      mod.flush.release();

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(List.of(at(1, 6, 5)), failedOf(state).skipped());
    }
  }

  /// A cell a unit wrote counts with what the game left in it whatever unit's write changed it, one
  /// whose reach does not hold the cell's chunk included. Here the batch's second unit, three
  /// chunks away, makes the game remove the dirt the first unit wrote, and the batch's flush fails,
  /// so the restoration puts both cells back and skips neither.
  @Test
  void aUnitCellALaterUnitChangesFromOutsideItsOwnReachIsPutBack() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 6, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(49, 5, 5, TxFixtures.AIR))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .reacts(at(49, 5, 5), TxFixtures.AIR, at(1, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      mod.flush.failNext();

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 49, 5, 5));
      // Both units went into the one batch whose flush failed, newest cell restored first.
      assertEquals(
          List.of(
              write(at(1, 6, 5), TxFixtures.DIRT, ItemDrops.SUPPRESS),
              write(at(49, 5, 5), TxFixtures.AIR, ItemDrops.SUPPRESS),
              write(at(49, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS),
              write(at(1, 6, 5), TxFixtures.STONE, ItemDrops.SUPPRESS)),
          game.writes());
    }
  }

  private static final Content LAVA = new Content.Plain("minecraft:lava", Map.of("level", "0"));
  private static final Content OBSIDIAN = new Content.Plain("minecraft:obsidian", Map.of());

  /// The fixtures' registry with the game's lava, so a request may write it.
  private static Registry withLava() {
    Registry base = TxFixtures.registry();
    var blocks = new LinkedHashMap<>(base.blocks());
    List<String> levels = IntStream.range(0, 16).mapToObj(Integer::toString).toList();
    blocks.put(
        "minecraft:lava",
        RegistryFixtures.family(
            new Registry.States(Map.of("level", levels), Map.of("level", "0"))));
    return new Registry(base.game(), base.mods(), blocks);
  }

  /// A cell the game sets again inside the unit's write of it, as it turns lava written beside
  /// water to obsidian, counts with what the game left in it as what the batch wrote. So when a
  /// later batch fails, the restoration puts the stone back instead of taking the obsidian for a
  /// change someone else made, and the journal line says so.
  @Test
  void aUnitCellTheGameSetAgainInsideItsOwnWriteIsPutBack() throws IOException {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, LAVA)),
                unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game().registry(withLava()), request)
            .nanosPerReading(TWENTY_MS)
            .reacts(at(1, 5, 5), LAVA, at(1, 5, 5), OBSIDIAN);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      assertEquals(OBSIDIAN, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      int writesBefore = game.writes().size();

      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertEquals(FailureCode.EXPECTATION_FAILED, failedOf(state).failure().code());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(
          List.of(write(at(1, 5, 5), TxFixtures.STONE, ItemDrops.SUPPRESS)),
          writesFrom(game, writesBefore));
      assertEquals(
          new JournalLines.BatchLine(
              List.of(new CellChange(at(1, 5, 5), TxFixtures.STONE, OBSIDIAN)), List.of()),
          batches(mod).get(0));
    }
  }
}
