package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.System.Logger.Level;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.core.game.HeldDropRefused;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;

/// Pins what the operator is told when the items a done transaction held do not all reach the
/// world, and that the mod never gives the game an item twice to make up for it. Each of the three
/// levers lies in a chunk of its own, (0, 0), (1, 0) and (2, 0), and the game drops it as an item
/// when the transaction removes the stone under it.
class HeldDropsReportTest {
  private static final String KEY = "site-a:apply:0001";
  private static final Content LEVER =
      new Content.Plain(
          "minecraft:lever", Map.of("face", "floor", "facing", "north", "powered", "false"));
  private static final List<Position> SUPPORTS = List.of(at(1, 5, 1), at(17, 5, 1), at(33, 5, 1));
  private static final String HOLDS =
      "Transaction site-a:apply:0001 holds 3 items its writes made the game drop in"
          + " minecraft:overworld, which it gives the game once its done line is durable.";
  private static final String ADDED =
      "Transaction site-a:apply:0001 added all 3 items its writes made the game drop.";

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  private static TransactionRequest request() {
    return TxFixtures.request(
        KEY,
        SUPPORTS.stream()
            .map(at -> List.<Cell>of(TxFixtures.over(at.x(), at.y(), at.z(), TxFixtures.AIR)))
            .toList());
  }

  /// A world where removing each support makes the game remove the lever on it.
  private static FakeGame levers(TransactionRequest request) {
    FakeGame game =
        TxFixtures.stoneUnder(TxFixtures.game(), request).full(TxFixtures.WORLD, -2, -2, 4, 4);
    for (Position support : SUPPORTS) {
      Position lever = at(support.x(), 6, support.z());
      game.cell(TxFixtures.WORLD, lever.x(), lever.y(), lever.z(), LEVER)
          .reacts(support, TxFixtures.AIR, lever, TxFixtures.AIR);
    }
    return game;
  }

  private static List<FakeGame.Popped> items() {
    return SUPPORTS.stream()
        .map(support -> new FakeGame.Popped(TxFixtures.WORLD, at(support.x(), 6, support.z())))
        .toList();
  }

  private static boolean ended(Harness mod) {
    Progress progress = mod.state(KEY).progress();
    return progress instanceof Progress.Done || progress instanceof Progress.Failed;
  }

  /// Runs until the done line is durable and the core waits for the entities of the first chunk,
  /// which the game loads only after a long while once the writes are over.
  private static void waitForEntities(Harness mod, FakeGame game) {
    game.tickUntil(() -> mod.log.at(Level.INFO).contains(HOLDS));
    game.slowEntities(0, 0, 1_000);
    game.awaitQueued();
    game.tick();
    game.tick();
  }

  /// Starts the mod again after a stop, and shows the transaction done with no item given twice.
  private static void restartedDoneWith(FakeGame game, List<FakeGame.Popped> added) {
    try (var restarted = Harness.droppingItems(game)) {
      assertInstanceOf(Progress.Done.class, restarted.state(KEY).progress());
      for (int tick = 0; tick < 5; tick++) {
        game.tick();
      }
      assertEquals(added, game.addedDrops());
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), restarted.log.at(Level.WARNING));
    }
  }

  @Test
  void aHandoffThatAddsEveryItemSaysHowManyItHeldAndThatAllWereAdded() {
    TransactionRequest request = request();
    FakeGame game = levers(request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> ended(mod));

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(items(), game.addedDrops());
      assertEquals(List.of(HOLDS, ADDED), mod.log.at(Level.INFO));
      assertEquals(List.of(), mod.log.at(Level.WARNING));
    }
  }

  /// Most transactions make the game drop nothing, so they must not fill the log.
  @Test
  void aTransactionThatHoldsNoItemLogsNothingAboutItems() {
    TransactionRequest request = request();
    FakeGame game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(() -> ended(mod));

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(), mod.log.lines());
    }
  }

  @Test
  void anItemTheGameRefusesIsCountedRefusedAndTheOnesAfterItNeverGiven() {
    TransactionRequest request = request();
    FakeGame game = levers(request).failCalls("addHeldDrop", () -> new HeldDropRefused(1), 2);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(game::shutDownRequested);

      assertEquals(
          List.of(
              "Transaction site-a:apply:0001 is done, but 2 of the 3 items its writes made the"
                  + " game drop in minecraft:overworld are not known to be in the world, because"
                  + " the game refused one: 1 added, 1 refused by the game, 0 given to the game"
                  + " without it confirming either, 1 never given to the game. They lie in chunks"
                  + " (1, 0), (2, 0). The mod never gives them to the game again."),
          mod.log.at(Level.WARNING));
      assertEquals(items().subList(0, 1), game.addedDrops());
      game.save(mod.transactions.fence);
    }
    game.crash();
    restartedDoneWith(game, items().subList(0, 1));
  }

  @Test
  void aGroupTheGameThrowsOnIsCountedUnconfirmedNotAddedOrRefused() {
    TransactionRequest request = request();
    FakeGame game =
        levers(request)
            .failCalls("addHeldDrop", () -> new IllegalStateException("the chunk went away"), 2);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      game.tickUntil(game::shutDownRequested);

      assertEquals(
          List.of(
              "Transaction site-a:apply:0001 is done, but 3 of the 3 items its writes made the"
                  + " game drop in minecraft:overworld are not known to be in the world, because"
                  + " the game threw while adding them: 0 added, 0 refused by the game, 3 given"
                  + " to the game without it confirming either, 0 never given to the game. They"
                  + " lie in chunks (0, 0), (1, 0), (2, 0). The mod never gives them to the game"
                  + " again."),
          mod.log.at(Level.WARNING));
      // The game did add the first before it threw, which the core cannot know.
      assertEquals(items().subList(0, 1), game.addedDrops());
      game.save(mod.transactions.fence);
    }
    game.crash();
    restartedDoneWith(game, items().subList(0, 1));
  }

  @Test
  void aStopWhileTheGameAddsAGroupCountsTheGroupUnconfirmedAndARestartAddsNothingAgain() {
    TransactionRequest request = request();
    FakeGame game = levers(request);
    try (var mod = Harness.droppingItems(game)) {
      game.onAddHeldDrop(() -> {
        if (game.addedDrops().size() == 1) {
          mod.transactions.stopping();
        }
      });
      mod.post(request);
      game.tickUntil(() -> !mod.log.at(Level.WARNING).isEmpty());

      assertEquals(
          List.of(
              "Transaction site-a:apply:0001 is done, but 3 of the 3 items its writes made the"
                  + " game drop in minecraft:overworld are not known to be in the world, because"
                  + " the server stopped while the game was adding them: 0 added, 0 refused by"
                  + " the game, 3 given to the game without it confirming either, 0 never given"
                  + " to the game. They lie in chunks (0, 0), (1, 0), (2, 0). The mod never gives"
                  + " them to the game again."),
          mod.log.at(Level.WARNING));
      game.save(mod.transactions.fence);
    }
    game.crash();
    restartedDoneWith(game, items());
  }

  @Test
  void aStopBeforeTheGameIsGivenAnItemCountsEveryItemNeverGiven() {
    TransactionRequest request = request();
    FakeGame game = levers(request);
    Harness mod = Harness.droppingItems(game);
    mod.post(request);
    waitForEntities(mod, game);
    game.save(mod.transactions.fence);

    mod.close();

    assertEquals(
        List.of(
            "Transaction site-a:apply:0001 is done, but 3 of the 3 items its writes made the"
                + " game drop in minecraft:overworld are not known to be in the world, because"
                + " the server stopped: 0 added, 0 refused by the game, 0 given to the game"
                + " without it confirming either, 3 never given to the game. They lie in chunks"
                + " (0, 0), (1, 0), (2, 0). The mod never gives them to the game again."),
        mod.log.at(Level.WARNING));
    game.crash();
    restartedDoneWith(game, List.of());
  }

  @Test
  void aStopBeforeTheDoneLineIsConfirmedSaysTheItemsAreLostOnlyIfTheTransactionReadsDone()
      throws InterruptedException {
    TransactionRequest request = request();
    FakeGame game = levers(request);
    Harness mod = Harness.droppingItems(game);
    mod.post(request);
    // The three units fit one batch, so the flush after the batch's is the done line's.
    game.tickUntil(() -> !game.heldDrops().isEmpty());
    game.awaitQueued();
    mod.flush.holdNext();
    game.tick();
    mod.flush.awaitHeld();
    assertEquals(List.of(HOLDS), mod.log.at(Level.INFO));

    mod.close();

    assertEquals(
        List.of(
            "Transaction site-a:apply:0001 held 3 items its writes made the game drop in"
                + " minecraft:overworld when the server stopped before its done line was"
                + " confirmed, and gave none of them to the game. If the transaction reads done"
                + " after the restart, they are lost; if it reads failed, its cells were put back"
                + " and no item is owed. They lie in chunks (0, 0), (1, 0), (2, 0)."),
        mod.log.at(Level.WARNING));
    assertEquals(List.of(), game.addedDrops());
  }

  /// A process that dies says nothing, and its log shows the handoff it announced and never
  /// finished.
  @Test
  void aProcessThatDiesLeavesTheAnnouncementWithoutTheLineThatAllWereAdded() throws Exception {
    TransactionRequest request = request();
    FakeGame game = levers(request);
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);
      waitForEntities(mod, game);

      mod.kill();

      assertEquals(List.of(HOLDS), mod.log.at(Level.INFO));
      assertEquals(List.of(), mod.log.at(Level.WARNING));
    }
    restartedDoneWith(game, List.of());
    assertTrue(game.heldDrops().isEmpty());
  }
}
