package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.ExecutionTestFixtures.chunk;
import static org.assemblyengine.sync.core.TransactionTestSupport.worldFor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Failure;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins the check, before the first write, of the neighbors of the cells a transaction changes: a
/// block beside, above or below a changed cell that the request does not name, whose support the
/// cell is and whose new content would not hold it, fails the transaction with `support_removed`
/// and nothing is written. The fake game answers whether a block loses its support from what the
/// test declares it depends on and which contents keep it, and refuses a question about a chunk the
/// core does not hold.
class SupportCheckTest {
  private static final String KEY = "site-a:apply:0001";
  // The key of a rollback transaction: the plan's id and the rollback receipt's id.
  private static final String ROLLBACK_KEY = "p-5160af9d302b9546:r-000000000002";

  // A torch at the edge of chunk (1,0), hung on a wall at the edge of chunk (0,0): the case the
  // snapshot of chunk (0,0) alone cannot see.
  private static final Position WALL = at(15, 5, 5);
  private static final Position TORCH = at(16, 5, 5);
  private static final Map<String, Mask> PREDICTED_HALF =
      Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));

  private static TransactionState run(Harness mod) {
    return run(mod, KEY);
  }

  private static TransactionState run(Harness mod, String key) {
    mod.game.tickUntil(() ->
        mod.state(key).progress() instanceof Progress.Done
            || mod.state(key).progress() instanceof Progress.Failed);
    assertEquals(0, mod.game.retainedNow(), "no chunk is still retained");
    return mod.state(key);
  }

  private static Failure failureOf(TransactionState state) {
    assertTrue(state.progress() instanceof Progress.Failed, state.toString());
    return ((Progress.Failed) state.progress()).failure();
  }

  /// The wall becoming air would take the torch beside it, which the request does not name, so the
  /// transaction fails with `support_removed` naming the torch, and nothing is written. The check
  /// retains the wall's chunk and then the torch's, and nothing else. The cells below and above the
  /// wall are asked about too, and lie in its chunk.
  @Test
  void aWallTheTransactionClearsUnderATorchItDoesNotNameFailsItBeforeAnyWrite() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(15, 5, 5, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      Failure failure = failureOf(state);
      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(TORCH)), failure.places());
      assertEquals(0, failure.unlisted());
      assertEquals(0, state.written());
      assertEquals(List.of(), game.writes());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 15, 5, 5));
      assertEquals(List.of(chunk(0, 0), chunk(1, 0)), game.retains());
      // Each side neighbor is asked about once, with what the cell is to hold.
      assertEquals(
          List.of(
              new FakeGame.SupportQuestion(at(14, 5, 5), WALL, TxFixtures.AIR),
              new FakeGame.SupportQuestion(TORCH, WALL, TxFixtures.AIR),
              new FakeGame.SupportQuestion(at(15, 5, 4), WALL, TxFixtures.AIR),
              new FakeGame.SupportQuestion(at(15, 5, 6), WALL, TxFixtures.AIR),
              new FakeGame.SupportQuestion(at(15, 4, 5), WALL, TxFixtures.AIR),
              new FakeGame.SupportQuestion(at(15, 6, 5), WALL, TxFixtures.AIR)),
          game.supportQuestions());
    }
  }

  /// A changed cell whose new content keeps the block beside it lets the transaction go on.
  @Test
  void aWallReplacedByContentThatStillHoldsTheTorchIsWritten() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(15, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE, TxFixtures.DIRT);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(1, state.written());
      assertTrue(
          game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(TORCH, WALL, TxFixtures.DIRT)));
    }
  }

  /// A write that differs from the cell only in a predicted property changes it, so a block that
  /// only the old value holds fails the transaction before anything is written.
  @Test
  void aBlockThatLosesItsSupportByAPredictedPropertyAloneFailsTheTransaction() {
    Content bottom = TxFixtures.stairs("north", "bottom");
    Content top = TxFixtures.stairs("north", "top");
    TransactionRequest request =
        TxFixtures.request(
            KEY, PREDICTED_HALF, List.of(List.of(TxFixtures.cell(15, 5, 5, bottom, top))));
    var game = worldFor(request).dependsOn(TORCH, WALL, bottom);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(TORCH)), failure.places());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A cell that holds its `write` already is not changed, so its neighbors are not asked about.
  @Test
  void aCellThatHoldsItsWriteAlreadyAsksAboutNoNeighbor() {
    TransactionRequest request =
        TxFixtures.request(
            KEY, List.of(List.of(TxFixtures.cell(15, 5, 5, TxFixtures.STONE, TxFixtures.STONE))));
    var game = worldFor(request).dependsOn(TORCH, WALL);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(List.of(), game.supportQuestions());
    }
  }

  /// A block the request names is the plan's to change, so it is no side neighbor, even in another
  /// unit.
  @Test
  void aBlockTheRequestNamesIsNotASideNeighbor() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(15, 5, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(16, 5, 5, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(TORCH, WALL);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      for (FakeGame.SupportQuestion question : game.supportQuestions()) {
        assertTrue(
            !question.dependent().equals(TORCH) && !question.dependent().equals(WALL),
            question.toString());
      }
    }
  }

  /// In a unit of more than one cell, a wall replaced by another block is air first, so a torch
  /// that the new block would hold but air would not is lost.
  @Test
  void aWallClearedToAirFirstLosesATorchTheNewBlockWouldHold() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(
                    TxFixtures.over(15, 5, 5, TxFixtures.DIRT),
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE, TxFixtures.DIRT);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(TORCH)), failure.places());
      assertTrue(
          game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(TORCH, WALL, TxFixtures.AIR)));
      assertEquals(List.of(), game.writes());
    }
  }

  /// A unit of one cell is not cleared first, so only its new content is asked about.
  @Test
  void aWallOfAUnitOfOneCellIsAskedAboutOnlyWithItsNewContent() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(15, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE, TxFixtures.DIRT);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      run(mod);

      assertEquals(
          List.of(new FakeGame.SupportQuestion(TORCH, WALL, TxFixtures.DIRT)),
          game.supportQuestions().stream()
              .filter(question -> question.dependent().equals(TORCH))
              .toList());
    }
  }

  /// A cell of a unit of more than one cell is written air first only when it goes from one block
  /// to another. A stair turned from north to south is the same block, so the torch beside it is
  /// asked about only with the new state, which keeps it.
  @Test
  void aCellThatKeepsItsBlockIsNotClearedToAirFirst() {
    Content north = TxFixtures.stairs("north", "bottom");
    Content south = TxFixtures.stairs("south", "bottom");
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(
                    TxFixtures.cell(15, 5, 5, north, south),
                    TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    var game = worldFor(request).dependsOn(TORCH, WALL, north, south);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      assertTrue(
          game.supportQuestions().contains(new FakeGame.SupportQuestion(TORCH, WALL, south)));
      assertTrue(
          !game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(TORCH, WALL, TxFixtures.AIR)));
    }
  }

  /// The check retains at most 1,024 chunks at once, though each of 1,500 cells lies at the east
  /// edge of its chunk, so that its side neighbor lies in the next.
  @Test
  void theCheckOfCellsAtChunkEdgesRetainsAtMost1024ChunksAtOnce() {
    var units = new ArrayList<List<Cell>>();
    for (int i = 0; i < 1500; i++) {
      units.add(
          List.of(TxFixtures.over(16L * (i % 38) + 15, 5, 16L * (i / 38) + 1, TxFixtures.DIRT)));
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request);
    game.full(TxFixtures.WORLD, -2, -2, 40, 40);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(1500, state.written());
      assertTrue(game.mostRetained() <= 1024, "retained at once: " + game.mostRetained());
    }
  }

  /// The places are the side neighbors ascending by y, then z and then x, whatever order the units
  /// come in, the first 64 of them, and `unlisted` counts the rest. Seventy cells, ten along x on
  /// each of seven layers, each lose the block on their south side.
  @Test
  void theNeighborsThatLoseTheirSupportAreListedByYThenZThenXUpTo64() {
    var units = new ArrayList<List<Cell>>();
    for (long y = 7; y >= 1; y--) {
      for (long x = 9; x >= 0; x--) {
        units.add(List.of(TxFixtures.over(x, y, 5, TxFixtures.AIR)));
      }
    }
    TransactionRequest request = TxFixtures.request(KEY, units);
    var game = worldFor(request);
    for (long y = 1; y <= 7; y++) {
      for (long x = 0; x <= 9; x++) {
        game.dependsOn(at(x, y, 6), at(x, y, 5), TxFixtures.STONE);
      }
    }
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      var expected = new ArrayList<Place>();
      for (long y = 1; y <= 7 && expected.size() < 64; y++) {
        for (long x = 0; x <= 9 && expected.size() < 64; x++) {
          expected.add(new Place.AtCell(at(x, y, 6)));
        }
      }
      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(expected, failure.places());
      assertEquals(6, failure.unlisted());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A cell that does not hold its `expect` comes before a neighbor that would lose its support,
  /// even when that neighbor's unit comes first.
  @Test
  void aCellThatDoesNotHoldItsExpectComesBeforeALostSupport() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(15, 5, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(1, 5, 9, TxFixtures.DIRT))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.change(TxFixtures.WORLD, 1, 5, 9, TxFixtures.grass("false"));

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.EXPECTATION_FAILED, failure.code());
      assertEquals(List.of(new Place.AtCell(at(1, 5, 9))), failure.places());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A chunk beside a changed cell that is not safe to load fails the transaction with
  /// `neighbor_unavailable` at that unit, before a cell of an earlier unit that does not hold its
  /// `expect`, and before a lost support. The chunks to 4 are full and the ones beyond are not, so
  /// chunk 4 is `unsafe`; its places ascend by z and then x, not in the unit's order, and the chunk
  /// is never retained.
  @Test
  void aSideNeighborChunkThatIsNotSafeFailsTheTransactionWithNeighborUnavailable() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(1, 5, 9, TxFixtures.DIRT)),
                List.of(
                    TxFixtures.over(8, 5, 63, TxFixtures.AIR),
                    TxFixtures.over(63, 5, 8, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(TORCH, WALL, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.change(TxFixtures.WORLD, 1, 5, 9, TxFixtures.grass("false"));

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.NEIGHBOR_UNAVAILABLE, failure.code());
      assertEquals(
          List.of(new Place.InChunk(chunk(4, 0)), new Place.InChunk(chunk(0, 4))),
          failure.places());
      assertEquals(List.of(), game.writes());
      assertEquals(List.of(chunk(0, 0), chunk(0, 3), chunk(3, 0)), game.retains());
    }
  }

  /// Within one unit, a chunk of its cells that is not safe comes before a chunk beside them that
  /// is not safe either.
  @Test
  void aChunkOfTheCellsThatIsNotSafeComesBeforeASideNeighborChunkThatIsNot() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(63, 5, 8, TxFixtures.AIR))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);
      game.undecodable(3, 0);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.CHUNK_UNAVAILABLE, failure.code());
      assertEquals(List.of(new Place.InChunk(chunk(3, 0))), failure.places());
      assertEquals(List.of(), game.writes());
    }
  }

  // A floor cell with a torch standing on it, and a ceiling cell with a lantern hanging from it,
  // each in the column of the cell the request changes.
  private static final Position FLOOR = at(5, 5, 5);
  private static final Position STANDING_TORCH = at(5, 6, 5);
  private static final Position CEILING = at(9, 5, 5);
  private static final Position HANGING_LANTERN = at(9, 4, 5);

  /// The floor becoming air takes the torch standing on it, which the request does not name, so the
  /// transaction fails with `support_removed` naming the torch, and nothing is written. The torch
  /// lies in the floor's chunk, so no other chunk is retained.
  @Test
  void aFloorTheTransactionClearsUnderATorchItDoesNotNameFailsItBeforeAnyWrite() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(5, 5, 5, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(STANDING_TORCH, FLOOR, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      Failure failure = failureOf(state);
      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(STANDING_TORCH)), failure.places());
      assertEquals(0, state.written());
      assertEquals(List.of(), game.writes());
      assertEquals(List.of(chunk(0, 0)), game.retains());
    }
  }

  /// A ceiling becoming air takes the lantern that hangs from it, the cell below.
  @Test
  void aCeilingTheTransactionClearsOverALanternItDoesNotNameFailsItBeforeAnyWrite() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(9, 5, 5, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(HANGING_LANTERN, CEILING, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(HANGING_LANTERN)), failure.places());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A floor replaced by content that still holds the torch lets the transaction go on, and the
  /// torch is asked about with the content the floor is to hold.
  @Test
  void aFloorReplacedByContentThatStillHoldsTheTorchIsWritten() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
    var game =
        worldFor(request).dependsOn(STANDING_TORCH, FLOOR, TxFixtures.STONE, TxFixtures.DIRT);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(1, state.written());
      assertTrue(
          game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(STANDING_TORCH, FLOOR, TxFixtures.DIRT)));
    }
  }

  /// The places of one failure are the neighbors beside, above and below a cell together, ascending
  /// by y, then z and then x.
  @Test
  void theNeighborsAboveBelowAndBesideACellAreListedByYThenZThenX() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(5, 5, 5, TxFixtures.AIR))));
    var game =
        worldFor(request)
            .dependsOn(at(5, 6, 5), FLOOR, TxFixtures.STONE)
            .dependsOn(at(6, 5, 5), FLOOR, TxFixtures.STONE)
            .dependsOn(at(5, 5, 4), FLOOR, TxFixtures.STONE)
            .dependsOn(at(5, 4, 5), FLOOR, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(
          List.of(
              new Place.AtCell(at(5, 4, 5)),
              new Place.AtCell(at(5, 5, 4)),
              new Place.AtCell(at(6, 5, 5)),
              new Place.AtCell(at(5, 6, 5))),
          failure.places());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A block above a cell that the request names is the plan's to change, so it is no neighbor,
  /// even in another unit.
  @Test
  void aBlockAboveOrBelowThatTheRequestNamesIsNotANeighbor() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(5, 5, 5, TxFixtures.AIR)),
                List.of(TxFixtures.cell(5, 6, 5, TxFixtures.STONE, TxFixtures.AIR)),
                List.of(TxFixtures.cell(5, 4, 5, TxFixtures.STONE, TxFixtures.AIR))));
    var game =
        worldFor(request)
            .dependsOn(STANDING_TORCH, FLOOR, TxFixtures.STONE)
            .dependsOn(at(5, 4, 5), FLOOR, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(3, state.written());
      for (FakeGame.SupportQuestion question : game.supportQuestions()) {
        assertTrue(
            !question.dependent().equals(STANDING_TORCH)
                && !question.dependent().equals(at(5, 4, 5)),
            question.toString());
      }
    }
  }

  /// A two-cell unit written through air, whose cells go in the order lowest first whichever order
  /// the unit lists them in, is not refused for the support one half takes from the other, since
  /// the request names both halves. A door replaced by tall grass lists its upper half first here.
  @Test
  void aTwoCellUnitClearedThroughAirIsNotRefusedAgainstItsOwnOtherHalf() {
    Position lower = at(5, 5, 5);
    Position upper = at(5, 6, 5);
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(
                    TxFixtures.cell(
                        5, 6, 5, TxFixtures.door("upper"), TxFixtures.tallGrass("upper")),
                    TxFixtures.cell(
                        5, 5, 5, TxFixtures.door("lower"), TxFixtures.tallGrass("lower")))));
    var game =
        worldFor(request)
            .dependsOn(upper, lower, TxFixtures.door("lower"))
            .dependsOn(lower, upper, TxFixtures.door("upper"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      for (FakeGame.SupportQuestion question : game.supportQuestions()) {
        assertTrue(
            !question.dependent().equals(lower) && !question.dependent().equals(upper),
            question.toString());
      }
    }
  }

  /// Only cells within the dimension's height are neighbors. The overworld of the fake game runs
  /// from y 0 to 255, so a cell on its bottom layer has no cell below it and one on its top layer
  /// none above it, and the game is asked about neither.
  @Test
  void aCellOnTheBottomOrTopLayerHasNoNeighborBelowOrAbove() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(5, 0, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(6, 255, 5, TxFixtures.AIR))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      assertEquals(
          List.of(
              new FakeGame.SupportQuestion(at(5, 1, 5), at(5, 0, 5), TxFixtures.AIR),
              new FakeGame.SupportQuestion(at(6, 254, 5), at(6, 255, 5), TxFixtures.AIR)),
          game.supportQuestions().stream()
              .filter(question -> question.dependent().y() != question.support().y())
              .toList());
    }
  }

  // The overworld of a 1.20.1 server, from y -64 to 319, listed after a dimension from y 0 to 255,
  // so that neither the first dimension listed nor a range from 0 to 255 gives its bounds.
  private static final long TALL_MIN_Y = -64;
  private static final long TALL_TOP = 319;

  private static FakeGame tallWorldFor(TransactionRequest request) {
    return TxFixtures.stoneUnder(
        TxFixtures.game()
            .withDimensions(
                new Info.Dimension(FakeGame.NETHER, 0, 256),
                new Info.Dimension(TxFixtures.WORLD, TALL_MIN_Y, 384)),
        request);
  }

  /// The height bounds are those of the request's dimension, not of another and not of a fixed
  /// range. In a dimension from y -64 to 319, listed after one from 0 to 255, a lantern at y -1
  /// hangs from a cell at y 0, a block on the bottom layer (y -64) from a cell at y -63 and one on
  /// the top layer (y 319) from a cell at y 318, so the transaction fails naming all three.
  @Test
  void aDimensionBelowZeroAsksAboutTheNeighborsOnItsBottomAndTopLayersAndBelowYZero() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(5, 0, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(6, TALL_MIN_Y + 1, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(7, TALL_TOP - 1, 5, TxFixtures.AIR))));
    var game =
        tallWorldFor(request)
            .dependsOn(at(5, -1, 5), at(5, 0, 5), TxFixtures.STONE)
            .dependsOn(at(6, TALL_MIN_Y, 5), at(6, TALL_MIN_Y + 1, 5), TxFixtures.STONE)
            .dependsOn(at(7, TALL_TOP, 5), at(7, TALL_TOP - 1, 5), TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(
          List.of(
              new Place.AtCell(at(6, TALL_MIN_Y, 5)),
              new Place.AtCell(at(5, -1, 5)),
              new Place.AtCell(at(7, TALL_TOP, 5))),
          failure.places());
      assertEquals(0, failure.unlisted());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A cell on the bottom layer of a dimension from y -64 to 319 has no cell below it and one on
  /// its top layer none above it, so the game is asked about neither, though y -65 and y 320 lie
  /// one past the range.
  @Test
  void aDimensionBelowZeroAsksAboutNoNeighborPastItsBottomOrTopLayer() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(TxFixtures.over(5, TALL_MIN_Y, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(6, TALL_TOP, 5, TxFixtures.AIR))));
    var game = tallWorldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      assertEquals(
          List.of(
              new FakeGame.SupportQuestion(
                  at(5, TALL_MIN_Y + 1, 5), at(5, TALL_MIN_Y, 5), TxFixtures.AIR),
              new FakeGame.SupportQuestion(
                  at(6, TALL_TOP - 1, 5), at(6, TALL_TOP, 5), TxFixtures.AIR)),
          game.supportQuestions().stream()
              .filter(question -> question.dependent().y() != question.support().y())
              .toList());
    }
  }

  // A carpet on the upper half of a door, which stays while the cell below it is not empty.
  private static final Position DOOR_LOWER = at(5, 5, 5);
  private static final Position DOOR_UPPER = at(5, 6, 5);
  private static final Position CARPET = at(5, 7, 5);

  private static Cell doorHalfReplaced(Position at, String half) {
    return TxFixtures.cell(
        at.x(), at.y(), at.z(), TxFixtures.door(half), TxFixtures.tallGrass(half));
  }

  /// A two-cell unit that replaces one block with another goes through air, so the carpet above its
  /// upper half, which any block there would hold, is dropped while the cell is air. The new
  /// content keeps the carpet and air does not, so the transaction fails naming the carpet, and
  /// nothing is written.
  @Test
  void aCarpetAboveAUnitClearedThroughAirFailsThoughTheNewContentWouldHoldIt() {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                List.of(
                    doorHalfReplaced(DOOR_LOWER, "lower"), doorHalfReplaced(DOOR_UPPER, "upper"))));
    var game =
        worldFor(request)
            .dependsOn(CARPET, DOOR_UPPER, TxFixtures.door("upper"), TxFixtures.tallGrass("upper"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod));

      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(CARPET)), failure.places());
      assertEquals(List.of(), game.writes());
      assertTrue(
          game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(CARPET, DOOR_UPPER, TxFixtures.AIR)));
    }
  }

  /// The same carpet over a unit of one cell, which is not cleared first, is asked about only with
  /// the new content, which keeps it, so the transaction is written.
  @Test
  void aCarpetAboveAUnitOfOneCellIsAskedAboutOnlyWithTheNewContent() {
    TransactionRequest request =
        TxFixtures.request(KEY, List.of(List.of(doorHalfReplaced(DOOR_UPPER, "upper"))));
    var game =
        worldFor(request)
            .dependsOn(CARPET, DOOR_UPPER, TxFixtures.door("upper"), TxFixtures.tallGrass("upper"));
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(
          List.of(new FakeGame.SupportQuestion(CARPET, DOOR_UPPER, TxFixtures.tallGrass("upper"))),
          game.supportQuestions().stream()
              .filter(question -> question.dependent().equals(CARPET))
              .toList());
    }
  }

  /// A rollback is a transaction like any, so the check reads the neighbors of the cells it clears.
  /// The apply laid two floor cells and the rollback, which lists them in the reverse order, clears
  /// them, but a torch nobody applied stands on one, so the rollback fails with `support_removed`
  /// naming it and writes nothing.
  @Test
  void aRollbackThatClearsAFloorUnderATorchNoReceiptPlacedFailsBeforeAnyWrite() {
    TransactionRequest request =
        TxFixtures.request(
            ROLLBACK_KEY,
            List.of(
                List.of(TxFixtures.over(6, 5, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(5, 5, 5, TxFixtures.AIR))));
    var game = worldFor(request).dependsOn(STANDING_TORCH, FLOOR, TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod, ROLLBACK_KEY);

      Failure failure = failureOf(state);
      assertEquals(FailureCode.SUPPORT_REMOVED, failure.code());
      assertEquals(List.of(new Place.AtCell(STANDING_TORCH)), failure.places());
      assertEquals(0, failure.unlisted());
      assertEquals(0, state.written());
      assertEquals(List.of(), game.writes());
    }
  }

  /// A block above a cell the rollback clears that stands on another cell is kept, and the rollback
  /// goes on.
  @Test
  void aRollbackWhoseNeighborsAreSupportedElsewhereIsWritten() {
    TransactionRequest request =
        TxFixtures.request(
            ROLLBACK_KEY,
            List.of(
                List.of(TxFixtures.over(6, 5, 5, TxFixtures.AIR)),
                List.of(TxFixtures.over(5, 5, 5, TxFixtures.AIR))));
    // The torch above the floor cell at (5,5,5) hangs on a wall at (4,6,5), which the rollback does
    // not touch.
    var game = worldFor(request).dependsOn(STANDING_TORCH, at(4, 6, 5), TxFixtures.STONE);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      TransactionState state = run(mod, ROLLBACK_KEY);

      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(2, state.written());
      assertTrue(
          game.supportQuestions()
              .contains(new FakeGame.SupportQuestion(STANDING_TORCH, FLOOR, TxFixtures.AIR)));
    }
  }

  /// A rollback whose cell has a neighbor in a chunk that is not safe to read is refused with
  /// `neighbor_unavailable`, since an unknown neighbor is never read as air, and nothing is
  /// written. Chunk 3 is `ok` and chunk 4, beside it, is `unsafe`.
  @Test
  void aRollbackWithANeighborInAChunkThatIsNotSafeFailsWithNeighborUnavailable() {
    TransactionRequest request =
        TxFixtures.request(
            ROLLBACK_KEY, List.of(List.of(TxFixtures.over(63, 5, 8, TxFixtures.AIR))));
    var game = worldFor(request);
    try (var mod = Harness.over(game)) {
      mod.post(request);

      Failure failure = failureOf(run(mod, ROLLBACK_KEY));

      assertEquals(FailureCode.NEIGHBOR_UNAVAILABLE, failure.code());
      assertEquals(List.of(new Place.InChunk(chunk(4, 0))), failure.places());
      assertEquals(List.of(), game.writes());
      assertEquals(List.of(chunk(3, 0)), game.retains());
    }
  }
}
