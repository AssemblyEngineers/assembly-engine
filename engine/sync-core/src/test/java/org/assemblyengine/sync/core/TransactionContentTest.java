package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.writtenPositions;
import static org.assemblyengine.sync.core.TransactionTestSupport.KEY;
import static org.assemblyengine.sync.core.TransactionTestSupport.TWENTY_MS;
import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;

/// Pins content equality and writes during transaction execution.
class TransactionContentTest {
  @Test
  void aCellThatAlreadyHoldsItsWriteIsNotWritten() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.STONE, TxFixtures.STONE),
                    TxFixtures.cell(2, 5, 5, TxFixtures.AIR, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(List.of(at(2, 5, 5)), writtenPositions(game));
      // A cell with no journal line is not covered by a confirmed flush, and a restart rebuilds
      // the same count from the journal.
      assertEquals(1, mod.state(KEY).written());
      assertTrue(mod.state(KEY).progress() instanceof Progress.Done);
    }
  }

  /// Dirt and grass are equal by the masks.
  @Test
  void aCellThatEqualsItsWriteByATransitionIsNotWritten() {
    var masks =
        Map.of(
            "minecraft:dirt",
            new Mask(List.of(), List.of(), List.of("minecraft:grass_block")),
            "minecraft:grass_block",
            new Mask(List.of("snowy"), List.of(), List.of("minecraft:dirt")));
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(unit(TxFixtures.cell(1, 5, 5, TxFixtures.DIRT, TxFixtures.grass("false")))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.grass("true"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(List.of(), game.writes());
      assertEquals(TxFixtures.grass("true"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      // The cell has no journal line, so no confirmed flush covers it, and a restart
      // rebuilds the same count from the journal.
      assertEquals(0, mod.state(KEY).written());
    }
  }

  /// The game sets a grass block's `snowy` from the block above, so a unit that takes the cover off
  /// changes the grass block before the unit that writes it is checked. Stone stands for the snow.
  @Test
  void anExpectHoldsAfterAnEarlierUnitChangedOnlyAMaskedProperty() {
    TransactionRequest request =
        takingTheCover(Map.of("minecraft:grass_block", TxFixtures.masking("snowy")));
    var game = covered(request);

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  @Test
  void anExpectFailsAfterAnEarlierUnitChangedAComparedProperty() {
    TransactionRequest request = takingTheCover(Map.of());
    var game = covered(request);

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      var failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(FailureCode.EXPECTATION_FAILED, failed.failure().code());
    }
  }

  private static TransactionRequest takingTheCover(Map<String, Mask> masks) {
    return TxFixtures.request(
        KEY,
        masks,
        List.of(
            unit(TxFixtures.cell(1, 6, 5, TxFixtures.STONE, TxFixtures.AIR)),
            unit(TxFixtures.cell(1, 5, 5, TxFixtures.grass("true"), TxFixtures.DIRT))));
  }

  private static FakeGame covered(TransactionRequest request) {
    var game =
        worldFor(request)
            .reacts(at(1, 6, 5), TxFixtures.AIR, at(1, 5, 5), TxFixtures.grass("false"));
    game.cell(TxFixtures.WORLD, 1, 6, 5, TxFixtures.STONE);
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.grass("true"));
    return game;
  }

  /// A predicted property is no difference to `expect`, and it alone calls for a write, which
  /// states it.
  @Test
  void aCellThatDiffersOnlyInAPredictedPropertyIsExpectedAndWritten() {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));
    Content planned = TxFixtures.stairs("north", "bottom");
    TransactionRequest request =
        TxFixtures.request(KEY, masks, List.of(unit(TxFixtures.cell(1, 5, 5, planned, planned))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.stairs("north", "top"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(planned, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(1, mod.state(KEY).written());
    }
  }

  /// A restore puts back a written cell of which the game has since changed a predicted property
  /// alone, and leaves as it is, without skipping it, one that differs from what it held only in
  /// such a property.
  @Test
  void aRestoreTakesACellThatDiffersOnlyInAPredictedPropertyForNobodyElsesChange() {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));
    Content before = TxFixtures.stairs("north", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(TxFixtures.over(1, 5, 5, TxFixtures.stairs("south", "bottom"))),
                unit(TxFixtures.cell(2, 5, 5, before, TxFixtures.stairs("east", "bottom"))),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
    FakeGame game =
        worldFor(request)
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(1, 5, 5), TxFixtures.stairs("south", "top"))
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(2, 5, 5), TxFixtures.stairs("north", "top"))
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(5, 5, 5), TxFixtures.grass("false"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      var failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.stairs("north", "top"), game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
    }
  }

  /// A cell beside the request of which a write changes a predicted property alone, such as a wall
  /// whose post was set by hand, is put back with the cells of the batch.
  @Test
  void aRestorePutsBackACellBesideTheRequestThatLostOnlyAPredictedProperty() {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));
    Content held = TxFixtures.stairs("north", "top");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
    FakeGame game =
        worldFor(request)
            .cell(TxFixtures.WORLD, 4, 5, 5, held)
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(4, 5, 5), TxFixtures.stairs("north", "bottom"))
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(5, 5, 5), TxFixtures.grass("false"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      var failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(held, game.memoryAt(TxFixtures.WORLD, 4, 5, 5));
    }
  }

  /// The wall loses its post with the stone on top of it, and nothing touches it again.
  @Test
  void aRestoreGivesAWallBackThePostItLostAlone() {
    TransactionRequest request = theStoneOffAWallThenALaterCell();
    FakeGame game = wallThatLosesItsPost(request);

    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);
      assertEquals(wall("none", "false"), game.memoryAt(TxFixtures.WORLD, 5, 10, 5));

      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);
      runToEnd(mod);

      var failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(wall("none", "true"), game.memoryAt(TxFixtures.WORLD, 5, 10, 5));
    }
  }

  /// Someone builds a wall beside one that lost its post, and the game connects the two. The cell
  /// still equals what the batch left, since the mask predicts both properties, and putting it back
  /// would take the connection away.
  @Test
  void aRestoreLeavesAWallTheGameHasWorkedOutAgain() {
    TransactionRequest request = theStoneOffAWallThenALaterCell();
    FakeGame game = wallThatLosesItsPost(request);

    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.tickUntil(() -> mod.state(KEY).written() == 1);

      game.change(TxFixtures.WORLD, 5, 10, 4, wall("none", "true"));
      game.change(TxFixtures.WORLD, 5, 10, 5, wall("low", "true"));
      game.change(TxFixtures.WORLD, 9, 5, 9, TxFixtures.AIR);
      runToEnd(mod);

      var failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(wall("low", "true"), game.memoryAt(TxFixtures.WORLD, 5, 10, 5));
      assertEquals(wall("none", "true"), game.memoryAt(TxFixtures.WORLD, 5, 10, 4));
    }
  }

  /// A corner stair goes straight when its partner goes. Someone sets another stair there before a
  /// restart restores the batch from the journal, and the game turns the corner the other way.
  @Test
  void aRestartLeavesAStairTheGameHasWorkedOutAgain() throws Exception {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("shape")));
    Content partner = TxFixtures.stairs("east", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(TxFixtures.cell(5, 10, 4, partner, TxFixtures.AIR)),
                unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
    FakeGame game =
        worldFor(request)
            .nanosPerReading(TWENTY_MS)
            .cell(TxFixtures.WORLD, 5, 10, 4, partner)
            .cell(TxFixtures.WORLD, 5, 10, 5, corner("inner_right"))
            .reacts(at(5, 10, 4), TxFixtures.AIR, at(5, 10, 5), corner("straight"));
    var first = Harness.over(game);
    first.post(request);
    game.tickUntil(() -> first.state(KEY).written() == 1);

    Content other = TxFixtures.stairs("west", "bottom");
    game.change(TxFixtures.WORLD, 5, 10, 4, other);
    game.change(TxFixtures.WORLD, 5, 10, 5, corner("inner_left"));
    game.save(first.transactions.fence);
    assertEquals(corner("inner_left"), game.diskAt(TxFixtures.WORLD, 5, 10, 5));

    first.kill();
    try (var second = Harness.over(game)) {
      var failed = assertInstanceOf(Progress.Failed.class, second.state(KEY).progress());
      assertEquals(FailureCode.STOPPED, failed.failure().code());
      assertEquals(List.of(at(5, 10, 4)), failed.skipped());
      assertEquals(corner("inner_left"), game.memoryAt(TxFixtures.WORLD, 5, 10, 5));
      assertEquals(other, game.memoryAt(TxFixtures.WORLD, 5, 10, 4));
    }
  }

  /// Takes the stone off a wall, then writes a cell elsewhere in a batch of its own, under a mask
  /// that predicts the wall's post and its connection to the north.
  private static TransactionRequest theStoneOffAWallThenALaterCell() {
    var masks =
        Map.of(
            "minecraft:cobblestone_wall",
            new Mask(List.of(), List.of(), List.of(), List.of("north", "up")));
    return TxFixtures.request(
        KEY,
        masks,
        List.of(
            unit(TxFixtures.over(5, 11, 5, TxFixtures.AIR)),
            unit(TxFixtures.over(9, 5, 9, TxFixtures.DIRT))));
  }

  private static FakeGame wallThatLosesItsPost(TransactionRequest request) {
    return worldFor(request)
        .nanosPerReading(TWENTY_MS)
        .cell(TxFixtures.WORLD, 5, 10, 5, wall("none", "true"))
        .reacts(at(5, 11, 5), TxFixtures.AIR, at(5, 10, 5), wall("none", "false"));
  }

  private static Content wall(String north, String up) {
    return new Content.Plain("minecraft:cobblestone_wall", Map.of("north", north, "up", up));
  }

  private static Content corner(String shape) {
    return new Content.Plain(
        "minecraft:oak_stairs", Map.of("facing", "north", "half", "bottom", "shape", shape));
  }

  /// The cells of a unit of more than one cell go through air on their way back, one of which the
  /// game has changed a predicted property among them.
  @Test
  void aCellThatDiffersOnlyInAPredictedPropertyStillGoesBackThroughAir() {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));
    Content planned = TxFixtures.stairs("north", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(TxFixtures.over(1, 5, 5, planned), TxFixtures.over(2, 5, 5, planned)),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT)),
                unit(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
    FakeGame game =
        worldFor(request)
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(1, 5, 5), TxFixtures.stairs("north", "top"))
            .reacts(at(3, 5, 5), TxFixtures.DIRT, at(5, 5, 5), TxFixtures.grass("false"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      List<Content> written =
          game.writes().stream()
              .filter(write -> write.at().equals(at(1, 5, 5)))
              .map(FakeGame.Write::content)
              .toList();
      // Air and the stair as the unit is written, then air and the stone as it is put back.
      assertEquals(List.of(TxFixtures.AIR, planned, TxFixtures.AIR, TxFixtures.STONE), written);
    }
  }

  /// A masked property.
  @Test
  void aWriteOfTheSameBlockKeepsWhatTheMaskNamesOfTheCell() {
    var masks = Map.of("minecraft:oak_stairs", TxFixtures.masking("facing"));
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            masks,
            List.of(
                unit(
                    TxFixtures.cell(
                        1,
                        5,
                        5,
                        TxFixtures.stairs("north", "bottom"),
                        TxFixtures.stairs("south", "top")))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.stairs("east", "bottom"));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertEquals(TxFixtures.stairs("east", "top"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// A masked payload tag.
  @Test
  void aWriteOfABlockEntityKeepsTheMaskedTagsOfTheCell() {
    var mask = new Mask(List.of(), List.of(List.of("Lock")), List.of());
    String held = new TxFixtures.Payload().number("Items", 1).number("Lock", 7).build();
    String expected = new TxFixtures.Payload().number("Items", 1).number("Lock", 0).build();
    String planned = new TxFixtures.Payload().number("Items", 2).number("Lock", 3).build();
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            Map.of("minecraft:chest", mask),
            List.of(
                unit(
                    TxFixtures.cell(
                        1, 5, 5, TxFixtures.chest(expected), TxFixtures.chest(planned)))));
    var game = TxFixtures.game();
    game.cell(TxFixtures.WORLD, 1, 5, 5, TxFixtures.chest(held));

    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      String kept = new TxFixtures.Payload().number("Items", 2).number("Lock", 7).build();
      assertEquals(TxFixtures.chest(kept), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// The setting `transaction_item_drops`.
  @Test
  void aWriteMayDropItemsOnlyWhenTheSettingAllowsIt() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var quiet = worldFor(request);
    var loud = worldFor(request);
    try (var mod = Harness.over(quiet);
        var dropping = Harness.droppingItems(loud)) {
      mod.post(request);
      dropping.post(request);

      runToEnd(mod);
      runToEnd(dropping);

      assertEquals(ItemDrops.SUPPRESS, quiet.writes().get(0).drops());
      assertEquals(ItemDrops.HOLD, loud.writes().get(0).drops());
    }
  }
}
