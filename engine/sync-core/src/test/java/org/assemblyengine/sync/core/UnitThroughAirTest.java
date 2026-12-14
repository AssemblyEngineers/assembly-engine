package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.TransactionTestSupport.runToEnd;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins how a unit that replaces one block with another is written: the cells that change from one
/// block to a different block that neither is air go to air first, lowest cell first, and only then
/// get their `write`, and a restoration puts them back the same way. A test reads the writes the
/// fake game saw and the cells it ends with, and makes the game clear a cell as the real game
/// clears the upper half of a door when the lower half goes, either by a reaction the test scripts
/// or, with [FakeGame#keepsHalvesWithTheirOwn], as it does for any half that loses the half of its
/// block.
class UnitThroughAirTest {
  private static final String KEY = "site-a:apply:0001";
  private static final Position LOWER = new Position(1, 5, 5);
  private static final Position UPPER = new Position(1, 6, 5);

  private static Cell replacing(Position at, Content from, Content to) {
    return TxFixtures.cell(at.x(), at.y(), at.z(), from, to);
  }

  /// The two halves of a block replaced by the two halves of another, from the lower half up as the
  /// plan lists a unit that removes a two-cell block.
  private static TransactionRequest twoHalvesReplaced() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                replacing(LOWER, TxFixtures.STONE, TxFixtures.DIRT),
                replacing(UPPER, TxFixtures.STONE, TxFixtures.DIRT))));
  }

  /// Each write the game saw, as the cell and what it was set to.
  private static List<String> writes(FakeGame game) {
    var writes = new ArrayList<String>();
    for (FakeGame.Write write : game.writes()) {
      writes.add(write.at() + " " + write.content().block());
    }
    return writes;
  }

  private static String set(Position at, Content content) {
    return at + " " + content.block();
  }

  @Test
  void aUnitThatReplacesEachBlockWithAnotherClearsAllItsCellsBeforePlacingAny() {
    TransactionRequest request = twoHalvesReplaced();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      assertInstanceOf(Progress.Done.class, state.progress());
      assertEquals(
          List.of(
              set(LOWER, TxFixtures.AIR),
              set(UPPER, TxFixtures.AIR),
              set(LOWER, TxFixtures.DIRT),
              set(UPPER, TxFixtures.DIRT)),
          writes(game));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      // The air is no change of its own: each cell counts once.
      assertEquals(2, state.written());
    }
  }

  @Test
  void aCellTheGameClearedWithTheCellBeforeItIsNotWrittenAirAgain() {
    TransactionRequest request = twoHalvesReplaced();
    var game = worldFor(request).reacts(LOWER, TxFixtures.AIR, UPPER, TxFixtures.AIR);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(
          List.of(
              set(LOWER, TxFixtures.AIR), set(LOWER, TxFixtures.DIRT), set(UPPER, TxFixtures.DIRT)),
          writes(game));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(2, mod.state(KEY).written());
    }
  }

  @Test
  void aCellThatGoesToAirIsWrittenItsAirOnceInTheAirStepAndOneFromAirInTheUnitsOrder() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    replacing(UPPER, TxFixtures.AIR, TxFixtures.DIRT),
                    replacing(LOWER, TxFixtures.STONE, TxFixtures.AIR))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(set(LOWER, TxFixtures.AIR), set(UPPER, TxFixtures.DIRT)), writes(game));
    }
  }

  @Test
  void aCellOfOneBlockInAnotherStateIsNotWrittenThroughAir() {
    var closed = TxFixtures.grass("false");
    var open = TxFixtures.grass("true");
    TransactionRequest request =
        TxFixtures.request(
            KEY, List.of(unit(replacing(LOWER, closed, open), replacing(UPPER, closed, open))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(set(LOWER, open), set(UPPER, open)), writes(game));
    }
  }

  @Test
  void aUnitOfOneCellIsNotWrittenThroughAir() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(unit(replacing(LOWER, TxFixtures.STONE, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(set(LOWER, TxFixtures.DIRT)), writes(game));
    }
  }

  @Test
  void aTransactionThatFailsAfterTheAirPutsEveryCellBackToWhatItHeld() {
    TransactionRequest request = twoHalvesReplaced();
    // The entities of the upper cell have nowhere to go, so the unit is written whole and then
    // restored.
    var game = worldFor(request).stuckAt(UPPER);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      TransactionState state = mod.state(KEY);
      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, state.progress());
      assertEquals(FailureCode.NO_SAFE_POSITION, failed.failure().code());
      assertEquals(List.of(), failed.skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(0, state.written());
    }
  }

  @Test
  void aWriteOfTheAirThatThrowsLeavesNoCellHoldingAirAfterTheRestoration() {
    TransactionRequest request = twoHalvesReplaced();
    // The second write, the air of the upper cell, throws once the air of the lower cell is
    // written.
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.failWrites(2);

      runToEnd(mod);

      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  @Test
  void aWriteOfTheNewHalfThatThrowsAfterTheAirLeavesNoCellHoldingAirAfterTheRestoration() {
    TransactionRequest request = twoHalvesReplaced();
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      // The fourth write, the dirt of the upper cell, throws after both cells hold air and the
      // lower cell holds dirt.
      game.failWrites(4);

      runToEnd(mod);

      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(List.of(), failed.skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertTrue(game.writes().size() > 4);
    }
  }

  /// Tall grass replaced by an oak door, from the lower half up as the plan lists a unit whose
  /// lowest cell's `from` has its partner in the unit.
  private static TransactionRequest tallGrassToDoor() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                replacing(LOWER, TxFixtures.tallGrass("lower"), TxFixtures.door("lower")),
                replacing(UPPER, TxFixtures.tallGrass("upper"), TxFixtures.door("upper")))));
  }

  @Test
  void aDoorWrittenOverTallGrassIsKeptWhenTheGameTurnsAHalfBesideAForeignHalfToAir() {
    TransactionRequest request = tallGrassToDoor();
    var game = worldFor(request).keepsHalvesWithTheirOwn();
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(TxFixtures.door("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.door("upper"), game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(2, mod.state(KEY).written());
    }
  }

  @Test
  void aFailedBatchOverADoorWrittenOverTallGrassRestoresBothHalvesOfTheTallGrass() {
    TransactionRequest request = tallGrassToDoor();
    var game = worldFor(request).keepsHalvesWithTheirOwn().stuckAt(UPPER);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      Progress.Failed failed = assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(FailureCode.NO_SAFE_POSITION, failed.failure().code());
      assertEquals(List.of(), failed.skipped());
      assertEquals(TxFixtures.tallGrass("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.tallGrass("upper"), game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(0, mod.state(KEY).written());
    }
  }

  @Test
  void aRestorationClearsTheCellsOfTheUnitToAirBeforeItPutsAnyBack() {
    TransactionRequest request = twoHalvesReplaced();
    var game = worldFor(request).stuckAt(UPPER);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      // The unit is written through air, then restored through air, the lowest cell cleared first
      // and the last cell put back first.
      assertEquals(
          List.of(
              set(LOWER, TxFixtures.AIR),
              set(UPPER, TxFixtures.AIR),
              set(LOWER, TxFixtures.DIRT),
              set(UPPER, TxFixtures.DIRT),
              set(LOWER, TxFixtures.AIR),
              set(UPPER, TxFixtures.AIR),
              set(UPPER, TxFixtures.STONE),
              set(LOWER, TxFixtures.STONE)),
          writes(game));
    }
  }

  /// A door replaced by tall grass, the cells listed upper half first as a rollback lists the unit
  /// of the apply that placed the door.
  private static TransactionRequest doorToTallGrassUpperFirst() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                replacing(UPPER, TxFixtures.door("upper"), TxFixtures.tallGrass("upper")),
                replacing(LOWER, TxFixtures.door("lower"), TxFixtures.tallGrass("lower")))));
  }

  /// The same unit, the cells listed lower half first.
  private static TransactionRequest doorToTallGrassLowerFirst() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                replacing(LOWER, TxFixtures.door("lower"), TxFixtures.tallGrass("lower")),
                replacing(UPPER, TxFixtures.door("upper"), TxFixtures.tallGrass("upper")))));
  }

  private static void assertClearsLowerHalfFirstAndDropsNoItem(TransactionRequest request) {
    var game = worldFor(request).keepsHalvesWithTheirOwn();
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(set(LOWER, TxFixtures.AIR), writes(game).get(0));
      // Clearing the upper half first would make the game pop the lower half as an item.
      assertEquals(List.of(), game.heldDrops());
      assertEquals(List.of(), game.addedDrops());
      assertEquals(TxFixtures.tallGrass("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.tallGrass("upper"), game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// The rollback of a door over tall grass lists the upper half first, and still clears the lower
  /// half first, so no door drops.
  @Test
  void aUnitListedUpperHalfFirstIsClearedLowerHalfFirstAndDropsNoItem() {
    assertClearsLowerHalfFirstAndDropsNoItem(doorToTallGrassUpperFirst());
  }

  /// The order of the clearing is the same when the unit lists the lower half first.
  @Test
  void aUnitListedLowerHalfFirstIsClearedLowerHalfFirstAndDropsNoItem() {
    assertClearsLowerHalfFirstAndDropsNoItem(doorToTallGrassLowerFirst());
  }

  /// A door whose lower cell goes to air and upper cell to stone, the cells listed in the order
  /// given.
  private static TransactionRequest doorToAirAndStone(boolean lowerFirst) {
    Cell lower = replacing(LOWER, TxFixtures.door("lower"), TxFixtures.AIR);
    Cell upper = replacing(UPPER, TxFixtures.door("upper"), TxFixtures.STONE);
    return TxFixtures.request(KEY, List.of(lowerFirst ? unit(lower, upper) : unit(upper, lower)));
  }

  private static void assertClearsDoorToAirAndStoneWithoutDropping(TransactionRequest request) {
    var game = worldFor(request).keepsHalvesWithTheirOwn();
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      // The lower half goes to air before the upper half goes to stone, and not again afterwards.
      assertEquals(List.of(set(LOWER, TxFixtures.AIR), set(UPPER, TxFixtures.STONE)), writes(game));
      assertEquals(List.of(), game.addedDrops());
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
      assertEquals(2, mod.state(KEY).written());
    }
  }

  /// The rollback of a door placed where the lower cell held air and the upper stone lists the
  /// lower half first, taking it to air, and the upper half to stone.
  @Test
  void aRollbackOfADoorPlacedOverAirAndStoneDropsNoItem() {
    assertClearsDoorToAirAndStoneWithoutDropping(doorToAirAndStone(true));
  }

  /// A door taken to air and stone with the upper cell listed first drops nothing either, since the
  /// cell that goes to air is cleared with the rest, lowest first.
  @Test
  void aUnitThatTakesADoorToAirAndStoneListedUpperHalfFirstDropsNoItem() {
    assertClearsDoorToAirAndStoneWithoutDropping(doorToAirAndStone(false));
  }

  /// The apply that places a door over air and stone, upper half first as the plan lists it, drops
  /// nothing.
  @Test
  void anApplyThatPlacesADoorOverAirAndStoneDropsNoItem() {
    var request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    replacing(UPPER, TxFixtures.STONE, TxFixtures.door("upper")),
                    replacing(LOWER, TxFixtures.AIR, TxFixtures.door("lower")))));
    var game = worldFor(request).keepsHalvesWithTheirOwn();
    try (var mod = Harness.droppingItems(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(List.of(), game.addedDrops());
      assertEquals(TxFixtures.door("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.door("upper"), game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// Cells at one y are cleared by ascending z, then ascending x.
  @Test
  void cellsAtOneHeightAreClearedByAscendingZThenX() {
    var a = new Position(1, 5, 5);
    var b = new Position(2, 5, 5);
    var c = new Position(1, 5, 6);
    var request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    replacing(c, TxFixtures.STONE, TxFixtures.DIRT),
                    replacing(b, TxFixtures.STONE, TxFixtures.DIRT),
                    replacing(a, TxFixtures.STONE, TxFixtures.DIRT))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Done.class, mod.state(KEY).progress());
      assertEquals(
          List.of(
              set(a, TxFixtures.AIR),
              set(b, TxFixtures.AIR),
              set(c, TxFixtures.AIR),
              set(c, TxFixtures.DIRT),
              set(b, TxFixtures.DIRT),
              set(a, TxFixtures.DIRT)),
          writes(game));
    }
  }

  /// A restoration clears the lowest cell first whatever order the unit lists them in, and puts the
  /// cells back in the order the batch holds them, the last first.
  @Test
  void aRestorationOfAUnitListedUpperHalfFirstClearsTheLowerHalfFirst() {
    var request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    replacing(UPPER, TxFixtures.STONE, TxFixtures.DIRT),
                    replacing(LOWER, TxFixtures.STONE, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(UPPER);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(
          List.of(
              set(LOWER, TxFixtures.AIR),
              set(UPPER, TxFixtures.AIR),
              set(UPPER, TxFixtures.DIRT),
              set(LOWER, TxFixtures.DIRT),
              set(LOWER, TxFixtures.AIR),
              set(UPPER, TxFixtures.AIR),
              set(UPPER, TxFixtures.STONE),
              set(LOWER, TxFixtures.STONE)),
          writes(game));
    }
  }

  @Test
  void aRestorationOfUnitsOfOneCellWritesNoAir() {
    var request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(replacing(LOWER, TxFixtures.STONE, TxFixtures.DIRT)),
                unit(replacing(UPPER, TxFixtures.STONE, TxFixtures.DIRT))));
    var game = worldFor(request).stuckAt(UPPER);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      runToEnd(mod);

      assertInstanceOf(Progress.Failed.class, mod.state(KEY).progress());
      assertEquals(
          List.of(
              set(LOWER, TxFixtures.DIRT),
              set(UPPER, TxFixtures.DIRT),
              set(UPPER, TxFixtures.STONE),
              set(LOWER, TxFixtures.STONE)),
          writes(game));
    }
  }
}
