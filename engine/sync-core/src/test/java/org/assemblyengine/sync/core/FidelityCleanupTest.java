package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Cleanup;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Purpose;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Route;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins fidelity runs in the scratch box and their cleanup, the `createTransaction` refusals that
/// reserve no key, the `TransactionState` members of a run, the `Cleanup` rules, and the
/// `restoreTransaction` rules: a run writes only the scratch box, holds the server from the tick it
/// is `done` until its cleanup is `restored`, and its cleanup puts back every cell it changed,
/// newest batch first, then reads each one back by the run's masks. A kill before the cleanup is
/// `restored` is cleaned up at the next start.
class FidelityCleanupTest {
  private static final String KEY = "site-a:sample:0001";
  private static final String PLAN_KEY = "site-a:apply:0002";
  private static final long TWENTY_MS = 20_000_000L;
  private static final Box SCRATCH =
      new Box(TxFixtures.WORLD, new Position(32, 0, 32), new Position(47, 255, 47));
  private static final Guards SCRATCH_ONLY = new Guards(List.of(), SCRATCH);
  private static final List<Place> ID = List.of(new Place.Parameter("id"));

  private static Harness mod(FakeGame game) {
    return Harness.over(game, SCRATCH_ONLY, Transactions.STALL);
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }

  /// A fidelity run with one unit of each cell, so a game whose work clock reads 20 ms later each
  /// time writes one batch a cell.
  private static TransactionRequest fidelity(Map<String, Mask> masks, Cell... cells) {
    var units = new ArrayList<List<Cell>>();
    for (Cell cell : cells) {
      units.add(List.of(cell));
    }
    return new TransactionRequest(
        KEY, TxFixtures.WORLD, TxFixtures.FAR, masks, units, Purpose.FIDELITY);
  }

  private static TransactionRequest fidelity(Cell... cells) {
    return fidelity(Map.of(), cells);
  }

  /// A plan transaction of one cell outside the scratch box.
  private static TransactionRequest plan() {
    return TxFixtures.request(
        PLAN_KEY, List.of(List.of(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
  }

  /// A game whose world holds what each cell of the requests expects.
  private static FakeGame gameFor(TransactionRequest... requests) {
    FakeGame game = TxFixtures.game();
    for (TransactionRequest request : requests) {
      TxFixtures.stoneUnder(game, request);
    }
    return game;
  }

  /// Sends `POST /v1/transactions/{id}/restore` with no body.
  private static Reply restore(Harness mod, String id) {
    return mod.routes.handle(
        new Request("POST", "/v1/transactions/" + id + "/restore", "", "Bearer " + Fixtures.KEY));
  }

  private static Reply restore(Harness mod) {
    return restore(mod, Harness.idOf(KEY));
  }

  private static Refusal restoreRefusal(Reply reply) {
    return Fixtures.refusal(reply, Route.RESTORE_TRANSACTION);
  }

  private static Refusal createRefusal(Reply reply) {
    return Fixtures.refusal(reply, Route.CREATE_TRANSACTION);
  }

  private static TransactionState stateIn(Reply reply) {
    Parsed<TransactionState> parsed = TransactionState.read(reply.bytes());
    if (parsed instanceof Parsed.Accepted<TransactionState> accepted) {
      return accepted.value();
    }
    throw new AssertionError("the body is not a state: " + parsed);
  }

  private static void runToDone(Harness mod) {
    mod.game.tickUntil(() -> mod.state(KEY).progress() instanceof Progress.Done);
  }

  private static List<Position> differingAfterCleanup(Harness mod) {
    mod.game.tickUntil(() -> mod.state(KEY).cleanup() instanceof Cleanup.Restored);
    return ((Cleanup.Restored) mod.state(KEY).cleanup()).differing();
  }

  private static List<Place> placesOf(Position... cells) {
    var places = new ArrayList<Place>();
    for (Position cell : cells) {
      places.add(new Place.AtCell(cell));
    }
    return places;
  }

  /// Two fidelity cells, one unit each, so a game whose work clock reads 20 ms later each time
  /// writes them in two batches.
  private static TransactionRequest twoBatches() {
    return fidelity(
        TxFixtures.over(40, 5, 40, TxFixtures.DIRT), TxFixtures.over(42, 5, 40, TxFixtures.DIRT));
  }

  /// A game for [#twoBatches] in which the first batch's write turns the grass at (41, 6, 40) to
  /// air and the second batch's turns that air to stone, so the cell is collateral of both batches
  /// with a different `before` in each.
  private static FakeGame gameWithACellBothBatchesChange(TransactionRequest request) {
    Position collateral = at(41, 6, 40);
    return gameFor(request)
        .nanosPerReading(TWENTY_MS)
        .cell(TxFixtures.WORLD, 41, 6, 40, TxFixtures.grass("false"))
        .reacts(at(40, 5, 40), TxFixtures.DIRT, collateral, TxFixtures.AIR)
        .reacts(at(42, 5, 40), TxFixtures.DIRT, collateral, TxFixtures.STONE);
  }

  // createTransaction

  @Test
  void aFidelityRunOnAServerWithNoScratchBoxIsRefusedNoScratchBox() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = Harness.over(gameFor(request))) {
      Reply reply = mod.post(request);

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.NO_SCRATCH_BOX, createRefusal(reply).code());
      assertEquals(List.of(new Place.Member("/purpose")), createRefusal(reply).places());
    }
  }

  /// Each cell outside the box is named, in the order of the request, and none inside it.
  @Test
  void aFidelityRunWithCellsOutsideTheScratchBoxIsRefusedOutsideScratchBox() {
    TransactionRequest request =
        fidelity(
            TxFixtures.over(48, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(40, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(31, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request))) {
      Reply reply = mod.post(request);

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.OUTSIDE_SCRATCH_BOX, createRefusal(reply).code());
      assertEquals(placesOf(at(48, 5, 40), at(31, 5, 40)), createRefusal(reply).places());
      assertEquals(404, mod.get(Harness.idOf(KEY)).status());
    }
  }

  /// A cell at the box's coordinates in another dimension lies outside it.
  @Test
  void aFidelityRunInAnotherDimensionIsRefusedOutsideScratchBox() {
    var request =
        new TransactionRequest(
            KEY,
            FakeGame.NETHER,
            TxFixtures.FAR,
            Map.of(),
            List.of(List.of(TxFixtures.over(40, 5, 40, TxFixtures.DIRT))),
            Purpose.FIDELITY);
    FakeGame game =
        TxFixtures.game()
            .withDimensions(TxFixtures.overworld(), new Info.Dimension(FakeGame.NETHER, 0, 256))
            .full(FakeGame.NETHER, -2, -2, 4, 4);
    try (var mod = mod(game)) {
      Reply reply = mod.post(request);

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.OUTSIDE_SCRATCH_BOX, createRefusal(reply).code());
      assertEquals(placesOf(at(40, 5, 40)), createRefusal(reply).places());
    }
  }

  /// `no_scratch_box` reserves no key, so the key is accepted when sent again.
  @Test
  void aKeyRefusedNoScratchBoxIsAcceptedWhenSentAgain() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    TransactionRequest again =
        TxFixtures.request(KEY, List.of(List.of(TxFixtures.over(5, 5, 5, TxFixtures.DIRT))));
    try (var mod = Harness.over(gameFor(request, again))) {
      assertEquals(RefusalCode.NO_SCRATCH_BOX, createRefusal(mod.post(request)).code());

      assertEquals(202, mod.post(again).status());
    }
  }

  /// `outside_scratch_box` reserves no key, so the key is accepted when sent again.
  @Test
  void aKeyRefusedOutsideScratchBoxIsAcceptedWhenSentAgain() {
    TransactionRequest request = fidelity(TxFixtures.over(48, 5, 40, TxFixtures.DIRT));
    TransactionRequest again = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request, again))) {
      assertEquals(RefusalCode.OUTSIDE_SCRATCH_BOX, createRefusal(mod.post(request)).code());

      assertEquals(202, mod.post(again).status());
    }
  }

  /// An accepted run is marked a fidelity run and has no cleanup while it is not `done`.
  @Test
  void aFidelityRunInTheScratchBoxIsAcceptedAsAFidelityRunWithNoCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request))) {
      Reply reply = mod.post(request);

      assertEquals(202, reply.status());
      TransactionState queued = stateIn(reply);
      assertEquals(Purpose.FIDELITY, queued.purpose());
      assertEquals(new Cleanup.None(), queued.cleanup());
      assertTrue(reply.body().contains("\"purpose\":\"fidelity\""), reply.body());
      assertFalse(reply.body().contains("cleanup"), reply.body());
    }
  }

  /// A run that is `done` awaits its cleanup, and its cells hold what it wrote until the cleanup.
  @Test
  void aFidelityRunThatIsDoneAwaitsItsCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request))) {
      mod.post(request);

      runToDone(mod);

      assertEquals(new Cleanup.Awaiting(), mod.state(KEY).cleanup());
      assertEquals(TxFixtures.DIRT, mod.game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
    }
  }

  /// A fidelity run that failed has no cleanup, so a restore of it is refused.
  @Test
  void aFidelityRunThatFailedHasNoCleanupAndIsRefusedNotAwaitingCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request))) {
      mod.post(request);

      // Someone else changes the cell before the run checks it, so its expectation fails.
      mod.game.change(TxFixtures.WORLD, 40, 5, 40, TxFixtures.AIR);
      mod.game.tickUntil(() -> mod.state(KEY).progress() instanceof Progress.Failed);

      assertEquals(new Cleanup.None(), mod.state(KEY).cleanup());
      Reply reply = restore(mod);
      assertEquals(409, reply.status());
      assertEquals(RefusalCode.NOT_AWAITING_CLEANUP, restoreRefusal(reply).code());
      assertEquals(ID, restoreRefusal(reply).places());
    }
  }

  /// No transaction is accepted while a run awaits its cleanup or is being restored, and one is
  /// once its cleanup is `restored`.
  @Test
  void noTransactionIsAcceptedUntilTheFidelityRunIsRestored() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request, plan()))) {
      mod.post(request);
      runToDone(mod);

      Reply awaiting = mod.post(plan());
      assertEquals(409, awaiting.status());
      assertEquals(RefusalCode.TRANSACTION_ACTIVE, createRefusal(awaiting).code());

      restore(mod);
      Reply restoring = mod.post(plan());
      assertEquals(409, restoring.status());
      assertEquals(RefusalCode.TRANSACTION_ACTIVE, createRefusal(restoring).code());

      differingAfterCleanup(mod);
      assertEquals(202, mod.post(plan()).status());
    }
  }

  // restoreTransaction

  /// The 202 holds the run's cleanup `restoring`, no cell changes before the next tick, the batches
  /// go back newest first, and a cleanup that put every cell back lists none differing.
  @Test
  void aRestorePutsEveryBatchBackNewestFirstAndFindsNothingDiffering() {
    TransactionRequest request =
        fidelity(
            TxFixtures.over(40, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(41, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(42, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request).nanosPerReading(TWENTY_MS);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      int writesBefore = game.writes().size();

      Reply reply = restore(mod);

      assertEquals(202, reply.status());
      TransactionState restoring = stateIn(reply);
      assertEquals(new Cleanup.Restoring(), restoring.cleanup());
      assertTrue(restoring.progress() instanceof Progress.Done, restoring.toString());
      assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));

      assertEquals(List.of(), differingAfterCleanup(mod));
      for (long x = 40; x <= 42; x++) {
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, x, 5, 40));
      }
      var restored = new ArrayList<Position>();
      for (FakeGame.Write write : game.writes().subList(writesBefore, game.writes().size())) {
        restored.add(write.at());
      }
      assertEquals(List.of(at(42, 5, 40), at(41, 5, 40), at(40, 5, 40)), restored);
      assertEquals(0, game.retainedNow());
    }
  }

  /// The readback compares by the masks of the run's request, so a game-owned property the game
  /// changed after the cell went back is not a difference, and another block is.
  @Test
  void theReadbackComparesEachCellByTheMasksOfTheRunsRequest() {
    TransactionRequest request =
        fidelity(
            Map.of("minecraft:grass_block", TxFixtures.masking("snowy")),
            TxFixtures.cell(40, 5, 40, TxFixtures.grass("false"), TxFixtures.DIRT),
            TxFixtures.over(41, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      restore(mod);
      // The run wrote one batch, which goes back in this tick; the readback is the next.
      game.tick();
      assertEquals(TxFixtures.grass("false"), game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 41, 5, 40));
      game.change(TxFixtures.WORLD, 40, 5, 40, TxFixtures.grass("true"));
      game.change(TxFixtures.WORLD, 41, 5, 40, TxFixtures.grass("false"));

      assertEquals(List.of(at(41, 5, 40)), differingAfterCleanup(mod));
    }
  }

  /// A predicted property the game changed after the cell went back is not a difference.
  @Test
  void theReadbackTakesNoAccountOfAPredictedProperty() {
    var masks =
        Map.of("minecraft:oak_stairs", new Mask(List.of(), List.of(), List.of(), List.of("half")));
    Content before = TxFixtures.stairs("north", "bottom");
    TransactionRequest request =
        fidelity(masks, TxFixtures.cell(40, 5, 40, before, TxFixtures.stairs("east", "bottom")));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      restore(mod);
      game.tick();
      game.change(TxFixtures.WORLD, 40, 5, 40, TxFixtures.stairs("north", "top"));

      assertEquals(List.of(), differingAfterCleanup(mod));
    }
  }

  /// A cell someone else changed after the run is left as it is, and the cells that differ are
  /// listed ascending by y, then z, then x, not in the order of the request.
  @Test
  void aCellSomeoneElseChangedIsLeftAsItIsAndListedDifferingInOrder() {
    TransactionRequest request =
        fidelity(
            TxFixtures.over(40, 6, 40, TxFixtures.DIRT),
            TxFixtures.over(42, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(41, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);

      game.change(TxFixtures.WORLD, 40, 6, 40, TxFixtures.grass("false"));
      game.change(TxFixtures.WORLD, 41, 5, 40, TxFixtures.AIR);

      restore(mod);

      assertEquals(List.of(at(41, 5, 40), at(40, 6, 40)), differingAfterCleanup(mod));
      assertEquals(TxFixtures.grass("false"), game.memoryAt(TxFixtures.WORLD, 40, 6, 40));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 41, 5, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 42, 5, 40));
    }
  }

  /// A collateral cell of the run's batch goes back with the rest, and the readback reads it too.
  @Test
  void aCollateralCellIsPutBackAndReadBack() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.AIR));
    FakeGame game =
        gameFor(request)
            .cell(TxFixtures.WORLD, 40, 6, 40, TxFixtures.grass("false"))
            .reacts(at(40, 5, 40), TxFixtures.AIR, at(40, 6, 40), TxFixtures.AIR);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 40, 6, 40));
      restore(mod);

      game.tick();
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.grass("false"), game.memoryAt(TxFixtures.WORLD, 40, 6, 40));
      game.change(TxFixtures.WORLD, 40, 6, 40, TxFixtures.DIRT);

      assertEquals(List.of(at(40, 6, 40)), differingAfterCleanup(mod));
    }
  }

  /// A collateral cell both batches changed goes back newest batch first, so it ends holding what
  /// it held before the first batch, and the readback compares it with that, not with what it held
  /// before the second.
  @Test
  void aCellBothBatchesChangedGoesBackToWhatItHeldBeforeTheFirst() {
    TransactionRequest request = twoBatches();
    FakeGame game = gameWithACellBothBatchesChange(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 41, 6, 40));

      restore(mod);

      assertEquals(List.of(), differingAfterCleanup(mod));
      assertEquals(TxFixtures.grass("false"), game.memoryAt(TxFixtures.WORLD, 41, 6, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 42, 5, 40));
    }
  }

  private static final Content DECLARED_CHEST =
      TxFixtures.chest(new TxFixtures.Payload().number("Lock", 1).build());
  private static final Content LOADED_CHEST =
      TxFixtures.chest(new TxFixtures.Payload().number("Lock", 2).build());

  /// A game whose chest at (40, 5, 40) loads its payload into something else, as a chest does that
  /// drops a stack of an item that does not exist, and says nothing of it.
  private static FakeGame gameThatChangesTheChestOnWrite(TransactionRequest request) {
    return gameFor(request).alters(at(40, 5, 40), DECLARED_CHEST, LOADED_CHEST);
  }

  /// A cell whose content the game changed as the run wrote it is still a cell the run wrote, not
  /// one someone else changed, so the cleanup puts back what it held and none differs.
  @Test
  void aCellTheGameChangedAsTheRunWroteItIsPutBack() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, DECLARED_CHEST));
    FakeGame game = gameThatChangesTheChestOnWrite(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      assertEquals(LOADED_CHEST, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));

      restore(mod);

      assertEquals(List.of(), differingAfterCleanup(mod));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
    }
  }

  /// The cleanup at the next start puts such a cell back too, from what the journal line says the
  /// batch left in it.
  @Test
  void aStartPutsACellTheGameChangedAsTheRunWroteItBack() throws IOException {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, DECLARED_CHEST));
    FakeGame game = gameThatChangesTheChestOnWrite(request);
    var first = mod(game);
    first.post(request);
    runToDone(first);
    game.save(first.transactions.fence);
    first.kill();

    try (var second = mod(game)) {
      assertEquals(new Cleanup.Restored(List.of()), second.state(KEY).cleanup());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
    }
  }

  /// A lookup answers `restoring` until the line that records `restored` is durable.
  @Test
  void aLookupAnswersRestoredOnlyOnceItsLineIsDurable() throws InterruptedException {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      mod.flush.holdNext();
      restore(mod);
      game.tick();
      game.tick();
      mod.flush.awaitHeld();

      for (int i = 0; i < 3; i++) {
        game.tick();
        assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
      }
      mod.flush.release();

      assertEquals(List.of(), differingAfterCleanup(mod));
    }
  }

  /// A line recording `restored` whose flush fails shuts the server down, and the run stays
  /// `restoring` with no other transaction accepted.
  @Test
  void aRestoredLineThatCannotBeFlushedShutsTheServerDown() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request, plan());
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      mod.flush.failNext();
      restore(mod);

      game.tickUntil(game::shutDownRequested);

      assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
      assertEquals(409, mod.post(plan()).status());
    }
  }

  /// A line recording `restored` whose flush stalls shuts the server down.
  @Test
  void aRestoredLineWhoseFlushStallsShutsTheServerDown() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = Harness.over(game, SCRATCH_ONLY, Duration.ofMillis(200))) {
      mod.post(request);
      runToDone(mod);
      mod.flush.holdNext();
      restore(mod);

      game.tickUntil(game::shutDownRequested);

      assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
    }
  }

  /// A broken invariant while a batch goes back shuts the server down, and the run stays
  /// `restoring`.
  @Test
  void aRestoreThatBreaksAnInvariantShutsTheServerDown() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      game.failWrites(1);
      restore(mod);

      game.tick();

      assertTrue(game.shutDownRequested());
      assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
      assertEquals(0, game.retainedNow());
    }
  }

  @Test
  void aRestoreOfAnIdNeverAcceptedIsRefusedTransactionUnknown() {
    try (var mod = mod(TxFixtures.game())) {
      Reply reply = restore(mod);

      assertEquals(404, reply.status());
      assertEquals(RefusalCode.TRANSACTION_UNKNOWN, restoreRefusal(reply).code());
      assertEquals(ID, restoreRefusal(reply).places());
    }
  }

  /// An id that does not match the schema, the empty one among them.
  @Test
  void aRestoreOfAnIdThatIsNotAnIdIsRefusedInvalidMembers() {
    try (var mod = mod(TxFixtures.game())) {
      for (String id : List.of("tx-123", "")) {
        Reply reply = restore(mod, id);

        assertEquals(400, reply.status(), id);
        assertEquals(RefusalCode.INVALID_MEMBERS, restoreRefusal(reply).code());
        assertEquals(ID, restoreRefusal(reply).places());
      }
    }
  }

  /// `/v1/transactions/restore` shares its slash between the prefix and the suffix of a restore, so
  /// it names no id: it matches no route, and is refused as any path the server does not serve is,
  /// naming nothing.
  @Test
  void aPostOfTransactionsRestoreWithNoIdMatchesNoRoute() {
    try (var mod = mod(TxFixtures.game())) {
      Reply reply =
          mod.routes.handle(
              new Request("POST", "/v1/transactions/restore", "", "Bearer " + Fixtures.KEY));

      assertEquals(400, reply.status());
      assertEquals(RefusalCode.INVALID_MEMBERS, restoreRefusal(reply).code());
      assertEquals(List.of(), restoreRefusal(reply).places());
    }
  }

  @Test
  void aRestoreOfAPlanTransactionIsRefusedNotFidelity() {
    try (var mod = mod(gameFor(plan()))) {
      mod.post(plan());
      mod.game.tickUntil(() -> mod.state(PLAN_KEY).progress() instanceof Progress.Done);

      Reply reply = restore(mod, Harness.idOf(PLAN_KEY));

      assertEquals(422, reply.status());
      assertEquals(RefusalCode.NOT_FIDELITY, restoreRefusal(reply).code());
      assertEquals(ID, restoreRefusal(reply).places());
      assertEquals(TxFixtures.DIRT, mod.game.memoryAt(TxFixtures.WORLD, 5, 5, 5));
    }
  }

  /// A run that is not `done` yet has no cleanup to begin.
  @Test
  void aRestoreOfAQueuedFidelityRunIsRefusedNotAwaitingCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    try (var mod = mod(gameFor(request))) {
      mod.post(request);

      Reply reply = restore(mod);

      assertEquals(409, reply.status());
      assertEquals(RefusalCode.NOT_AWAITING_CLEANUP, restoreRefusal(reply).code());
      assertEquals(ID, restoreRefusal(reply).places());
    }
  }

  /// A run whose cleanup is `restoring` or `restored` is refused, and the refusal does not begin
  /// the cleanup again.
  @Test
  void aRestoreOfARunRestoringOrRestoredIsRefusedNotAwaitingCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      assertEquals(202, restore(mod).status());

      Reply restoring = restore(mod);
      assertEquals(409, restoring.status());
      assertEquals(RefusalCode.NOT_AWAITING_CLEANUP, restoreRefusal(restoring).code());

      differingAfterCleanup(mod);
      int writesAfter = game.writes().size();
      Reply restored = restore(mod);
      assertEquals(409, restored.status());
      assertEquals(RefusalCode.NOT_AWAITING_CLEANUP, restoreRefusal(restored).code());
      for (int i = 0; i < 3; i++) {
        game.tick();
      }
      assertEquals(writesAfter, game.writes().size());
    }
  }

  /// Two restores that race both find the run `awaiting` before either begins its cleanup. The
  /// server thread then moves the run to `restoring` for the first only, and the second, finding it
  /// `restoring`, begins nothing.
  @Test
  void ofTwoRacingRestoresOnlyTheFirstToReachTheServerThreadBeginsTheCleanup() {
    TransactionRequest request = fidelity(TxFixtures.over(40, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request);
    try (var mod = mod(game)) {
      mod.post(request);
      runToDone(mod);
      String id = Harness.idOf(KEY);

      Optional<TransactionState> first =
          game.onServerThread(() -> mod.transactions.beginCleanup(id));
      Optional<TransactionState> second =
          game.onServerThread(() -> mod.transactions.beginCleanup(id));

      assertEquals(new Cleanup.Restoring(), first.orElseThrow().cleanup());
      assertEquals(Optional.empty(), second);
      assertEquals(new Cleanup.Restoring(), mod.state(KEY).cleanup());
    }
  }

  // Startup

  /// A run that awaited its cleanup when the server was killed is cleaned up before the mod accepts
  /// a request, a cell someone else changed is left and listed, and the cleanup is durable, so a
  /// second start puts nothing back.
  @Test
  void aStartCleansUpARunThatAwaitedItsCleanup() throws IOException {
    TransactionRequest request =
        fidelity(
            TxFixtures.over(40, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(41, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request, plan());
    var first = mod(game);
    first.post(request);
    runToDone(first);

    game.change(TxFixtures.WORLD, 41, 5, 40, TxFixtures.AIR);
    game.save(first.transactions.fence);
    assertEquals(TxFixtures.DIRT, game.diskAt(TxFixtures.WORLD, 40, 5, 40));
    first.kill();

    try (var second = mod(game)) {
      TransactionState state = second.state(KEY);
      assertEquals(new Cleanup.Restored(List.of(at(41, 5, 40))), state.cleanup());
      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 41, 5, 40));
      assertEquals(0, game.retainedNow());
      game.save(second.transactions.fence);
    }
    int writesAfter = game.writes().size();
    try (var third = mod(game)) {
      assertEquals(new Cleanup.Restored(List.of(at(41, 5, 40))), third.state(KEY).cleanup());
      assertEquals(writesAfter, game.writes().size());
      assertEquals(202, third.post(plan()).status());
    }
  }

  /// A run the server was killed while restoring, with one of its two batches back, is cleaned up
  /// at the next start from its journal.
  @Test
  void aStartCleansUpARunThatWasRestoring() throws IOException {
    TransactionRequest request =
        fidelity(
            TxFixtures.over(40, 5, 40, TxFixtures.DIRT),
            TxFixtures.over(41, 5, 40, TxFixtures.DIRT));
    FakeGame game = gameFor(request).nanosPerReading(TWENTY_MS);
    var first = mod(game);
    first.post(request);
    runToDone(first);
    restore(first);
    game.tick();
    assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 41, 5, 40));
    assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
    game.save(first.transactions.fence);
    first.kill();

    try (var second = mod(game)) {
      assertEquals(new Cleanup.Restored(List.of()), second.state(KEY).cleanup());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 41, 5, 40));
    }
  }

  /// The cleanup at the next start also puts the batches back newest first, so a collateral cell
  /// both batches changed ends holding what it held before the first, and the readback compares it
  /// with that.
  @Test
  void aStartPutsACellBothBatchesChangedBackToWhatItHeldBeforeTheFirst() throws IOException {
    TransactionRequest request = twoBatches();
    FakeGame game = gameWithACellBothBatchesChange(request);
    var first = mod(game);
    first.post(request);
    runToDone(first);
    assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 41, 6, 40));
    game.save(first.transactions.fence);
    first.kill();

    try (var second = mod(game)) {
      assertEquals(new Cleanup.Restored(List.of()), second.state(KEY).cleanup());
      assertEquals(TxFixtures.grass("false"), game.memoryAt(TxFixtures.WORLD, 41, 6, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 40, 5, 40));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 42, 5, 40));
    }
  }
}
