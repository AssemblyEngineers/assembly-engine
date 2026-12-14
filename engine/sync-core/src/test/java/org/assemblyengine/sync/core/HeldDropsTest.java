package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins that with `transaction_item_drops` on, the items the game drops while the mod writes are
/// held and added once the transaction is done, and a transaction that fails adds none. The fake
/// game drops an item for each block it removes in turn, and holds, adds or forgets it as the core
/// asks. `CellAccessTest` of the 1.20.1 binding pins that the binding holds the entities the game
/// would have added.
class HeldDropsTest {
  private static final String KEY = "site-a:apply:0001";
  private static final Content LEVER =
      new Content.Plain(
          "minecraft:lever", Map.of("face", "floor", "facing", "north", "powered", "false"));

  private static List<Cell> unit(Cell... cells) {
    return List.of(cells);
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  private static FakeGame.Popped popped(Position at) {
    return new FakeGame.Popped(TxFixtures.WORLD, at);
  }

  private static boolean ended(TransactionState state) {
    return state.progress() instanceof Progress.Done || state.progress() instanceof Progress.Failed;
  }

  private static void runToEnd(Harness mod) {
    mod.game.tickUntil(() -> ended(mod.state(KEY)));
  }

  /// A world where removing the stone at (1,5,5) makes the game remove the lever on it.
  private static FakeGame leverOnStone(TransactionRequest request) {
    return TxFixtures.stoneUnder(TxFixtures.game(), request)
        .cell(TxFixtures.WORLD, 1, 6, 5, LEVER)
        .reacts(at(1, 5, 5), TxFixtures.AIR, at(1, 6, 5), TxFixtures.AIR);
  }

  private static TransactionRequest removeOneSupport() {
    return TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR))));
  }

  /// The item is not in the world while the transaction runs. It is added once the transaction is
  /// done, and a lookup that answers `done` finds it there.
  @Test
  void aTransactionHoldsTheItemsTheGameDropsAndAddsThemWhenItIsDone() {
    TransactionRequest request = removeOneSupport();
    var game = leverOnStone(request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> !game.writes().isEmpty());

      assertEquals(List.of(popped(at(1, 6, 5))), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(popped(at(1, 6, 5))), game.addedDrops());
      assertEquals(0, game.retainedNow());
    }
  }

  /// The items of every batch are added, in the order the game dropped them, and only when the last
  /// batch is done, not as each batch is confirmed.
  @Test
  void aTransactionOfSeveralBatchesAddsTheItemsOfAllOfThemInOrderAtTheEnd() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.AIR))));
    var game =
        leverOnStone(request)
            .nanosPerReading(20_000_000L)
            .cell(TxFixtures.WORLD, 3, 6, 5, LEVER)
            .reacts(at(3, 5, 5), TxFixtures.AIR, at(3, 6, 5), TxFixtures.AIR);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);

      assertEquals(List.of(), game.addedDrops());

      runToEnd(mod);

      assertEquals(List.of(popped(at(1, 6, 5)), popped(at(3, 6, 5))), game.addedDrops());
    }
  }

  /// The case of a door popped by the game: the transaction fails in a later batch, after the first
  /// batch was confirmed and its item was held. The cells go back and no item is added.
  @Test
  void aTransactionThatFailsInALaterBatchAddsNoItemAndLeavesNoneHeld() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
    var game = leverOnStone(request).nanosPerReading(20_000_000L);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      assertEquals(List.of(popped(at(1, 6, 5))), game.heldDrops());
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, state.progress());
      assertEquals(FailureCode.EXPECTATION_FAILED, failed.failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());
    }
  }

  /// A transaction that fails in the batch it is writing adds no item either. The second unit
  /// expects the dirt on the stone, which the first unit's write removes in turn, so it passes the
  /// check before the first write and fails once the first unit has popped the dirt and its item is
  /// held. (The fake registry has no lever, so dirt stands on the stone here.)
  @Test
  void aTransactionThatFailsInTheBatchInFlightAddsNoItem() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.AIR)),
                unit(TxFixtures.cell(1, 6, 5, TxFixtures.DIRT, TxFixtures.STONE))));
    var game = leverOnStone(request).cell(TxFixtures.WORLD, 1, 6, 5, TxFixtures.DIRT);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(FailureCode.EXPECTATION_FAILED, failed.failure().code());
      assertEquals(List.of(popped(at(1, 6, 5))), game.discardedDrops());
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// The transaction is done and durable when the items are added, so a break then cannot fail it:
  /// it stays `done`, its cells stay written, and the server stops, as for a break while it closes.
  /// The fake game breaks the retain of the first chunk of items.
  @Test
  void aBreakWhileTheItemsAreAddedLeavesTheTransactionDoneAndStopsTheServer() {
    TransactionRequest request = removeOneSupport();
    var game = leverOnStone(request);
    game.onRetain(() -> {
      if (!game.heldDrops().isEmpty()) {
        throw new IllegalStateException("the chunk is no longer full");
      }
    });
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      game.tickUntil(game::shutDownRequested);
      for (int tick = 0; tick < 5; tick++) {
        game.tick();
      }

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(List.of(), game.discardedDrops());
      assertEquals(List.of(), game.addedDrops());
    }
  }

  /// A support at a slot of the chunk with an index, 38 chunks to a row.
  private static Position support(int chunk, int slot) {
    return at(16L * (chunk % 38) + 1 + slot, 5, 16L * (chunk / 38) + 1);
  }

  private static TransactionRequest removing(List<Position> supports) {
    return TxFixtures.request(
        KEY,
        supports.stream()
            .map(at -> unit(TxFixtures.over(at.x(), at.y(), at.z(), TxFixtures.AIR)))
            .toList());
  }

  /// A world where removing each support makes the game remove the lever on it.
  private static FakeGame leversOn(TransactionRequest request, List<Position> supports) {
    FakeGame game =
        TxFixtures.stoneUnder(TxFixtures.game(), request).full(TxFixtures.WORLD, -2, -2, 40, 40);
    for (Position support : supports) {
      Position lever = at(support.x(), 6, support.z());
      game.cell(TxFixtures.WORLD, lever.x(), lever.y(), lever.z(), LEVER)
          .reacts(support, TxFixtures.AIR, lever, TxFixtures.AIR);
    }
    return game;
  }

  private static List<FakeGame.Popped> itemsOf(List<Position> supports) {
    return supports.stream().map(support -> popped(at(support.x(), 6, support.z()))).toList();
  }

  /// Items lying in 1,500 chunks are added in groups, so no more than 1,024 chunks are retained at
  /// once, and every item is added in the order the game dropped it.
  @Test
  void itemsInMoreThan1024ChunksAreAddedInGroupsWithoutRetainingMoreThan1024AtOnce() {
    var supports = new ArrayList<Position>();
    for (int chunk = 0; chunk < 1500; chunk++) {
      supports.add(support(chunk, 0));
    }
    TransactionRequest request = removing(supports);
    var game = leversOn(request, supports);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(itemsOf(supports), game.addedDrops());
      assertEquals(List.of(), game.heldDrops());
      assertTrue(game.mostRetained() <= 1024, "retained at once: " + game.mostRetained());
      assertEquals(0, game.retainedNow());
    }
  }

  /// A group is a run of consecutive drops, cut where the next drop would bring in the 1,025th
  /// chunk, not a split by chunk: a drop in a chunk the group already holds stays in it, and the
  /// items of one chunk may be added in two groups, so the order of the game holds.
  @Test
  void aGroupIsARunOfConsecutiveDropsSoItemsOfOneChunkMayBeAddedInTwoGroups() {
    var supports = new ArrayList<Position>();
    for (int chunk = 0; chunk < 1024; chunk++) {
      supports.add(support(chunk, 0));
    }
    // A second item in the first chunk, dropped after the first 1,024, then five more chunks and a
    // third item in the first chunk, which the second group adds.
    supports.add(support(0, 2));
    for (int chunk = 1024; chunk < 1029; chunk++) {
      supports.add(support(chunk, 0));
    }
    supports.add(support(0, 4));
    TransactionRequest request = removing(supports);
    var game = leversOn(request, supports);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(itemsOf(supports), game.addedDrops());
      assertTrue(game.mostRetained() <= 1024, "retained at once: " + game.mostRetained());
      assertEquals(0, game.retainedNow());
    }
  }

  /// The done line that cannot be made durable fails the transaction, and the items are not added
  /// before the line is durable, so none is.
  @Test
  void aTransactionWhoseDoneLineFailsAddsNoItem() {
    TransactionRequest request = removeOneSupport();
    var game = leverOnStone(request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      // The done line fails; its cut and the failed line that follows do not.
      mod.flush.failFlushes(true);

      runToEnd(mod);

      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(FailureCode.FAULT, failed.failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(LEVER, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());
    }
  }

  /// The game loads the entities of a chunk over the ticks after it is retained, so the items of a
  /// neighbor chunk are added only once they are loaded, and the transaction is `done` only after.
  @Test
  void theItemsAreAddedOnlyOnceTheEntitiesOfTheirChunkAreLoaded() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(15, 5, 5, TxFixtures.AIR))));
    var game =
        TxFixtures.stoneUnder(TxFixtures.game(), request)
            .cell(TxFixtures.WORLD, 16, 6, 5, LEVER)
            .reacts(at(15, 5, 5), TxFixtures.AIR, at(16, 6, 5), TxFixtures.AIR)
            .slowEntities(1, 0, 3);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(popped(at(16, 6, 5))), game.addedDrops());
      assertEquals(0, game.retainedNow());
    }
  }

  /// With the setting off the game drops nothing the core could hold or add.
  @Test
  void aTransactionWithDropsOffHoldsAndAddsNothing() {
    TransactionRequest request = removeOneSupport();
    var game = leverOnStone(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());
    }
  }
}
