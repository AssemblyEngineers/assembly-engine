package org.assemblyengine.sync.core;

import static org.assemblyengine.sync.core.ExecutionTestFixtures.at;
import static org.assemblyengine.sync.core.TransactionTestSupport.ended;
import static org.assemblyengine.sync.core.TransactionTestSupport.unit;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.FailureCode;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;

/// Pins the journal and the restoration at startup: a server killed at any point of a transaction
/// comes back with the world as it was before, except at cells someone else changed, before it
/// accepts a request. A kill here drops everything a journal flush did not confirm and everything
/// the game held only in memory, unless a test keeps the journal's bytes as a killed process leaves
/// them; a chunk save honors the fence, as the game's save does.
class TransactionRestorationTest {
  private static final String KEY = "site-a:apply:0001";
  private static final long TWENTY_MS = 20_000_000L;

  private static TransactionState stateOf(Harness mod, String key) {
    return mod.state(key);
  }

  private static Progress.Failed failedOf(TransactionState state) {
    return (Progress.Failed) state.progress();
  }

  private static TransactionRequest threeBatches() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT)),
            unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT)),
            unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT))));
  }

  /// Runs a request until its last batch is written and confirmed, the line that says it is done is
  /// written but not durable, and the chunks are saved to disk: the moment a kill leaves a
  /// transaction running with all of its cells on disk.
  ///
  /// @param cells how many cells the request changes
  private static void runToTheDoneLine(Harness mod, int cells) throws Exception {
    mod.game.tickUntil(() -> mod.game.writes().size() == cells);
    mod.game.awaitQueued();
    mod.flush.holdNext();
    mod.game.tick();
    mod.flush.awaitHeld();
    mod.game.save(mod.transactions.fence);
  }

  /// The fence keeps an unconfirmed write off disk, and the kill drops its line, so the restart
  /// counts nothing.
  @Test
  void aBatchWhoseFlushWasNeverConfirmedLeavesTheWorldAsItWasBecauseTheFenceKeptItOffDisk()
      throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    first.flush.holdNext();
    game.tick();
    game.tick();
    first.flush.awaitHeld();
    // The game autosaves while the journal line is on its way to disk.
    game.save(first.transactions.fence);
    int writesBefore = game.writes().size();

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertTrue(state.progress() instanceof Progress.Failed, state.toString());
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      for (long x = 1; x <= 3; x++) {
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, x, 5, 5));
      }
      // The disk held no write, so there was nothing to put back.
      assertEquals(writesBefore, game.writes().size());
      assertEquals(0, game.retainedNow());
    }
  }

  /// Kills the process but not the machine, which keeps every byte the journal wrote: a batch line
  /// whose flush never returned is whole on disk at the restart. Only the transaction's own file is
  /// kept, because the writer confirms one line at a time, so the line being flushed is the only
  /// unconfirmed one and lies in that file.
  private static void killKeepingTheJournal(Harness mod, String key) throws IOException {
    Path file = mod.game.journalDirectory().resolve(JournalLines.fileOf(Harness.idOf(key)));
    byte[] written = Files.readAllBytes(file);
    mod.kill();
    Files.write(file, written);
  }

  /// A restart counts a complete batch line whose flush was never confirmed, and restores it, which
  /// changes nothing because the fence kept it off disk. Of three batches the first is confirmed,
  /// the second is whole on disk but unconfirmed and the third was never written, so the count
  /// after the restart is neither the live count nor `cells`.
  @Test
  void aWholeBatchLineWhoseFlushWasNeverConfirmedCountsAsWrittenAfterARestart() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request).nanosPerReading(TWENTY_MS);
    var first = Harness.over(game);
    first.post(request);
    game.tickUntil(() -> stateOf(first, KEY).written() == 1);
    game.save(first.transactions.fence);
    first.flush.holdNext();
    game.tick();
    first.flush.awaitHeld();
    game.save(first.transactions.fence);
    assertEquals(1, first.state(KEY).written());
    assertEquals(TxFixtures.DIRT, game.diskAt(TxFixtures.WORLD, 1, 5, 5));
    assertEquals(TxFixtures.STONE, game.diskAt(TxFixtures.WORLD, 2, 5, 5));
    int writesBefore = game.writes().size();

    killKeepingTheJournal(first, KEY);
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(2, state.written());
      assertEquals(3, state.cells());
      assertEquals(List.of(), failedOf(state).skipped());
      for (long x = 1; x <= 3; x++) {
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, x, 5, 5));
      }
      // Only the confirmed batch reached disk, so restoring it is the only write.
      assertEquals(writesBefore + 1, game.writes().size());
      assertEquals(0, game.retainedNow());
    }
  }

  @Test
  void aConfirmedBatchThatReachedDiskIsRestoredAtStartup() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);
    assertEquals(TxFixtures.DIRT, game.diskAt(TxFixtures.WORLD, 2, 5, 5));
    assertTrue(first.state(KEY).progress() instanceof Progress.Running);

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(3, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      for (long x = 1; x <= 3; x++) {
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, x, 5, 5));
      }
      assertEquals(0, game.retainedNow());
    }
  }

  /// A cell that already held its write has no journal line, so it counts neither while the
  /// transaction runs nor in the count a restart rebuilds.
  @Test
  void writtenCountsTheSameCellsWhileRunningAndAfterARestart() throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(2, 5, 5, TxFixtures.STONE, TxFixtures.STONE),
                    TxFixtures.cell(3, 5, 5, TxFixtures.AIR, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 2);
    TransactionState running = first.state(KEY);
    assertEquals(2, running.written());
    assertEquals(3, running.cells());

    first.kill();
    try (var second = Harness.over(game)) {
      assertEquals(running.written(), stateOf(second, KEY).written());
    }
  }

  /// Newest batch first.
  @Test
  void startupRestoresTheNewestBatchFirstAndTheLastCellOfABatchFirst() throws Exception {
    TransactionRequest request =
        TxFixtures.request(
            KEY,
            List.of(
                unit(
                    TxFixtures.cell(1, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(2, 5, 5, TxFixtures.AIR, TxFixtures.DIRT)),
                unit(TxFixtures.over(3, 5, 5, TxFixtures.DIRT)),
                unit(
                    TxFixtures.cell(4, 5, 5, TxFixtures.AIR, TxFixtures.DIRT),
                    TxFixtures.cell(5, 5, 5, TxFixtures.AIR, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request).nanosPerReading(TWENTY_MS);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 5);
    int writesBefore = game.writes().size();

    first.kill();
    try (var second = Harness.over(game)) {
      List<Position> restored = new ArrayList<>();
      for (FakeGame.Write write : game.writes().subList(writesBefore, game.writes().size())) {
        restored.add(write.at());
      }
      assertEquals(
          List.of(at(5, 5, 5), at(4, 5, 5), at(3, 5, 5), at(2, 5, 5), at(1, 5, 5)), restored);
      assertEquals(5, stateOf(second, KEY).written());
    }
  }

  /// A crash in the middle of writing a registry line.
  @Test
  void aLastJournalLineCutShortIsIgnoredAndTheRegistryIsMendedBeforeItIsAppendedTo()
      throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);

    // The kill leaves seven bytes of the unconfirmed done line in the registry.
    first.killTearing(7);
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      try (var journal = new Journal(game.journalDirectory(), Journal::force)) {
        List<Journal.Span> lines = journal.scan(Journal.REGISTRY);
        assertEquals(2, lines.size());
        String text =
            Files.readString(
                game.journalDirectory().resolve(Journal.REGISTRY), StandardCharsets.UTF_8);
        assertTrue(text.endsWith("\n"));
        for (Journal.Span line : lines) {
          Parsed<TransactionState> parsed =
              TransactionState.read(journal.read(Journal.REGISTRY, line));
          assertTrue(parsed instanceof Parsed.Accepted, "a registry line is a state: " + parsed);
        }
      }
    }
  }

  /// A crash in the middle of writing a batch line: a line cut short is not complete, so it does
  /// not count.
  @Test
  void aBatchLineCutShortIsNotARestoredBatchAndItsCellsWereNeverOnDisk() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    first.flush.holdNext();
    game.tick();
    game.tick();
    first.flush.awaitHeld();
    game.save(first.transactions.fence);

    first.killTearing(40);
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// A `queued` transaction.
  @Test
  void aTransactionKilledBeforeItsFirstTickIsFailedStoppedAndWritesNothing() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(0, state.written());
      assertEquals(List.of(), game.writes());
    }
  }

  @Test
  void aCellSomeoneElseChangedSinceTheWriteIsSkippedReportedAndLeftAlone() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);

    var player =
        new Content.Plain("minecraft:oak_stairs", Map.of("facing", "north", "half", "top"));
    game.change(TxFixtures.WORLD, 2, 5, 5, player);
    game.save(first.transactions.fence);

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(List.of(at(2, 5, 5)), failedOf(state).skipped());
      assertEquals(player, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 3, 5, 5));
    }
  }

  /// A unit that replaces the two halves of tall grass with the two halves of a door.
  private static TransactionRequest tallGrassToDoor() {
    return TxFixtures.request(
        KEY,
        List.of(
            unit(
                TxFixtures.cell(1, 5, 5, TxFixtures.tallGrass("lower"), TxFixtures.door("lower")),
                TxFixtures.cell(
                    1, 6, 5, TxFixtures.tallGrass("upper"), TxFixtures.door("upper")))));
  }

  /// The startup restoration puts a block two cells tall back through air, because the game turns a
  /// restored half beside a half of the door to air, and the half beside it with it.
  @Test
  void startupRestoresATwoCellBlockThatReplacedAnotherThroughAir() throws Exception {
    TransactionRequest request = tallGrassToDoor();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request).keepsHalvesWithTheirOwn();
    var first = Harness.over(game);
    first.post(request);
    // The air of the lower cell, which the game turns the upper cell to with it, then the door.
    runToTheDoneLine(first, 3);
    assertEquals(TxFixtures.door("upper"), game.diskAt(TxFixtures.WORLD, 1, 6, 5));

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(2, state.written());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.tallGrass("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.tallGrass("upper"), game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// A cell of the unit someone else changed is not cleared to air, and is skipped and reported,
  /// while the cell beside it is put back through air.
  @Test
  void startupSkipsACellOfAThroughAirUnitSomeoneElseChangedAndRestoresTheOther() throws Exception {
    TransactionRequest request = tallGrassToDoor();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request).keepsHalvesWithTheirOwn();
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);

    game.change(TxFixtures.WORLD, 1, 6, 5, TxFixtures.DIRT);
    game.save(first.transactions.fence);

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(List.of(at(1, 6, 5)), failedOf(state).skipped());
      assertEquals(TxFixtures.tallGrass("lower"), game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 6, 5));
    }
  }

  /// A restoration is safe to repeat.
  @Test
  void aKillDuringARestorationIsFinishedAtStartupWithoutBlamingTheCellsAlreadyRestored()
      throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request).nanosPerReading(TWENTY_MS);
    var first = Harness.over(game);
    first.post(request);
    game.tickUntil(() -> stateOf(first, KEY).written() == 2);
    game.save(first.transactions.fence);

    // The third unit fails its check, and the restoration of the other two begins.
    game.change(TxFixtures.WORLD, 3, 5, 5, TxFixtures.AIR);
    game.tickUntil(() -> stateOf(first, KEY).progress() instanceof Progress.Restoring);
    game.tick();
    assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
    assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    game.save(first.transactions.fence);

    first.kill();
    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(List.of(), failedOf(state).skipped());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      assertEquals(TxFixtures.AIR, game.memoryAt(TxFixtures.WORLD, 3, 5, 5));
    }
  }

  @Test
  void theStateOfEveryTransactionSurvivesARestartAndItsKeyStaysUsed() throws Exception {
    TransactionRequest done =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest failing =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(TxFixtures.stoneUnder(TxFixtures.game(), done), failing);
    var first = Harness.over(game);
    first.post(done);
    game.tickUntil(() -> ended(stateOf(first, KEY)));

    game.change(TxFixtures.WORLD, 2, 5, 5, TxFixtures.AIR);
    first.post(failing);
    game.tickUntil(() -> ended(stateOf(first, "site-a:apply:0002")));
    TransactionState doneBefore = first.state(KEY);
    TransactionState failedBefore = first.state("site-a:apply:0002");
    game.save(first.transactions.fence);
    int writesBefore = game.writes().size();

    first.kill();
    try (var second = Harness.over(game)) {
      assertEquals(doneBefore, second.state(KEY));
      assertEquals(failedBefore, second.state("site-a:apply:0002"));
      assertEquals(409, second.post(done).status());
      assertEquals(writesBefore, game.writes().size());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// Every state holds the fingerprint of its body, and after a restart over a registry written
  /// before states held one, the mod takes it from the transaction's file, for a transaction that
  /// ended and for one the restart fails with `stopped`.
  @Test
  void everyStateNamesItsBodyEvenAfterARestartOverARegistryWithoutFingerprints() throws Exception {
    TransactionRequest done =
        TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
    TransactionRequest stopped =
        TxFixtures.request(
            "site-a:apply:0002", List.of(unit(TxFixtures.over(2, 5, 5, TxFixtures.DIRT))));
    var game = TxFixtures.stoneUnder(TxFixtures.stoneUnder(TxFixtures.game(), done), stopped);
    var first = Harness.over(game);
    first.post(done);
    game.tickUntil(() -> ended(stateOf(first, KEY)));
    first.post(stopped);
    assertEquals(TxFixtures.recorded(done), first.state(KEY).request());
    assertEquals(TxFixtures.recorded(stopped), first.state("site-a:apply:0002").request());

    first.kill();
    Path registry = game.journalDirectory().resolve(Journal.REGISTRY);
    String lines = Files.readString(registry, StandardCharsets.UTF_8);
    String unrecorded = lines.replaceAll(",\"request\":\"sha256:[0-9a-f]{64}\"", "");
    assertFalse(unrecorded.contains("\"request\""));
    Files.writeString(registry, unrecorded, StandardCharsets.UTF_8);
    try (var second = Harness.over(game)) {
      assertTrue(second.state(KEY).progress() instanceof Progress.Done);
      assertEquals(TxFixtures.recorded(done), second.state(KEY).request());
      TransactionState failed = second.state("site-a:apply:0002");
      assertEquals(FailureCode.STOPPED, failedOf(failed).failure().code());
      assertEquals(TxFixtures.recorded(stopped), failed.request());
    }
  }

  /// Restoration cannot be refused: a journal that is gone stops the start.
  @Test
  void anAcceptedTransactionWhoseJournalFileIsMissingStopsTheStart() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    first.kill();
    Files.delete(game.journalDirectory().resolve(JournalLines.fileOf(Harness.idOf(KEY))));

    assertThrows(IllegalStateException.class, () -> Harness.over(game));
  }

  /// A start restores before it binds its port. A socket that stays open the whole test holds the
  /// port, so the bind fails and the failure itself shows what had been done by then. No port is
  /// freed or probed, so nothing can take it in between.
  @Test
  void aServerRestoresBeforeItBindsItsPort() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);
    first.kill();
    var retains = new AtomicInteger();
    game.onRetain(retains::incrementAndGet);

    var loopback = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
    try (var held = new ServerSocket(0, 1, loopback)) {
      var config =
          new SyncConfig(
              Fixtures.KEY,
              held.getLocalPort(),
              Fixtures.SCHEDULE,
              false,
              org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE);

      assertThrows(BindException.class, () -> SyncServer.start(game, config));
    }

    assertTrue(retains.get() > 0, "the restoration ran before the bind failed");
    assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
  }

  /// A start restores before it accepts any request.
  @Test
  void aServerAnswersTheRestoredStateOnceItListens() throws Exception {
    TransactionRequest request = threeBatches();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    runToTheDoneLine(first, 3);
    first.kill();
    var config =
        new SyncConfig(
            Fixtures.KEY,
            0,
            Fixtures.SCHEDULE,
            false,
            org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE);

    try (SyncServer server = SyncServer.start(game, config)) {
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 2, 5, 5));
      var uri =
          URI.create(
              "http://127.0.0.1:"
                  + server.address().getPort()
                  + "/v1/transactions/"
                  + Harness.idOf(KEY));
      HttpResponse<String> reply =
          HttpClient.newHttpClient()
              .send(
                  HttpRequest.newBuilder(uri)
                      .header("Authorization", "Bearer " + Fixtures.KEY)
                      .GET()
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
      assertEquals(200, reply.statusCode());
      Parsed<TransactionState> parsed =
          TransactionState.read(reply.body().getBytes(StandardCharsets.UTF_8));
      TransactionState state = ((Parsed.Accepted<TransactionState>) parsed).value();
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertFalse(server.fence().holds(TxFixtures.WORLD, 0, 0));
    }
  }

  // Lines that failed to reach the journal, with the bytes a failed write leaves behind. The server
  // is closed, not killed, because the bytes of a failed write stay on disk when nothing crashes.

  private static TransactionRequest oneCell() {
    return TxFixtures.request(KEY, List.of(unit(TxFixtures.over(1, 5, 5, TxFixtures.DIRT))));
  }

  /// The registry's `queued` line is cut short by a full disk, the answer is 500, and the same
  /// request sent again is accepted and runs.
  @Test
  void aQueuedLineCutShortIsCutOffSoTheRequestSentAgainRunsAndTheModStartsAfterARestart()
      throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    // The request's file and its directory entry are down; the queued line loses its last 10 bytes.
    first.flush.tearAfter(2, 10);

    assertEquals(500, first.post(request).status());
    assertEquals(404, first.get(Harness.idOf(KEY)).status());
    assertEquals(202, first.post(request).status());
    game.tickUntil(() -> ended(stateOf(first, KEY)));
    assertTrue(first.state(KEY).progress() instanceof Progress.Done);
    first.close();

    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertTrue(state.progress() instanceof Progress.Done, state.toString());
      assertEquals(1, state.written());
      assertEquals(TxFixtures.DIRT, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// A key is reserved when, and only when, the mod answers 202 with it, also across a restart. The
  /// `queued` line is whole on disk but its flush failed.
  @Test
  void aQueuedLineWhoseFlushFailedDoesNotReserveItsKeyAfterARestart() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    // The request's file and its directory entry are flushed, the queued line is not, and the
    // flush of its cut holds.
    first.flush.failFlushes(false, false, true, false);

    assertEquals(500, first.post(request).status());
    first.close();

    try (var second = Harness.over(game)) {
      assertEquals(404, second.get(Harness.idOf(KEY)).status());
      assertEquals(202, second.post(request).status());
      game.tickUntil(() -> ended(stateOf(second, KEY)));
      assertTrue(second.state(KEY).progress() instanceof Progress.Done);
    }
  }

  /// A done line whose flush failed does not make the transaction read `done` after a restart when
  /// the line that says it failed did not reach the registry either.
  @Test
  void aDoneLineWhoseFlushFailedIsNotReadAsDoneAfterARestart() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    game.tick();
    game.tick();
    game.awaitQueued();
    // The done line fails, then the failed line fails; both cuts hold.
    first.flush.failFlushes(true, false, true, false);
    game.tickUntil(() -> ended(stateOf(first, KEY)));
    assertEquals(FailureCode.FAULT, failedOf(first.state(KEY)).failure().code());
    assertTrue(game.shutDownRequested());
    first.close();

    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertTrue(state.progress() instanceof Progress.Failed, state.toString());
      assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// A done line whose flush failed is cut off, so the failed line that follows is the last state
  /// of the transaction after a restart. The transaction ends `failed` with `fault`, never `done`.
  @Test
  void aDoneLineWhoseFlushFailedIsFollowedByTheFailedLineAndTheRestartReadsFailed()
      throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    game.tick();
    game.tick();
    game.awaitQueued();
    first.flush.failFlushes(true, false);
    game.tickUntil(() -> ended(stateOf(first, KEY)));
    assertFalse(game.shutDownRequested());
    first.close();

    try (var second = Harness.over(game)) {
      TransactionState state = stateOf(second, KEY);
      assertEquals(FailureCode.FAULT, failedOf(state).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
    }
  }

  /// The server thread fails, restores and asks for the shutdown while the disk answers neither the
  /// flush of the done line nor the cut that takes the line off the registry. A cut on the server
  /// thread would wait for the disk, as a truncation waits for the writeback that a stalled flush
  /// waits for, and the tick would freeze.
  @Test
  void aStalledDoneLineFailsAndShutsTheServerDownWhileTheFlushAndTheCutAreHeld() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.stallingAfter(game, Duration.ofMillis(100));
    try {
      first.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      first.flush.holdNext();
      first.flush.holdNextCut();
      game.tick();
      first.flush.awaitHeld();

      assertTimeoutPreemptively(
          Duration.ofSeconds(10), () -> game.tickUntil(() -> ended(stateOf(first, KEY))));

      assertEquals(FailureCode.DURABILITY_STALLED, failedOf(first.state(KEY)).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      first.flush.awaitCutHeld();
    } finally {
      first.close();
    }
  }

  /// A done line whose flush stalls is in the file when the stall time ends, and the failed line
  /// queues behind the flush. The server stops before the disk answers, so the failed line is never
  /// written, and the restart must not read `done` for a transaction that was restored and shown as
  /// failed.
  @Test
  void aDoneLineWhoseFlushStalledIsNotReadAsDoneAfterACleanStop() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.stallingAfter(game, Duration.ofMillis(100));
    try {
      first.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      first.flush.holdNext();
      game.tick();
      first.flush.awaitHeld();
      game.tickUntil(() -> ended(stateOf(first, KEY)));
      assertEquals(FailureCode.DURABILITY_STALLED, failedOf(first.state(KEY)).failure().code());
      assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      assertTrue(game.shutDownRequested());
      first.flush.awaitCutDone();

      // The stop gives up on the flush, which the disk has not answered: the files stay as they
      // are.
      try (var second = Harness.over(game)) {
        TransactionState state = stateOf(second, KEY);
        assertTrue(state.progress() instanceof Progress.Failed, state.toString());
        assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      }
    } finally {
      first.close();
    }
  }

  /// The write of the done line outlasts the stall time, so when the stall asks for the cut no
  /// flush is under way. The disk then answers the write and holds its flush, and the server stops.
  /// Every write returned, so the restart must not read `done` for a transaction a lookup answered
  /// `failed`.
  @Test
  void aDoneLineWhoseWriteOutlastsTheStallIsNotReadAsDoneAfterAStop() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.stallingAfter(game, Duration.ofMillis(100));
    try {
      first.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      first.flush.holdNextWrite();
      first.flush.holdNext();
      game.tick();
      first.flush.awaitWriteHeld();
      game.tickUntil(() -> ended(stateOf(first, KEY)));
      assertEquals(FailureCode.DURABILITY_STALLED, failedOf(first.state(KEY)).failure().code());
      assertTrue(game.shutDownRequested());

      first.flush.releaseWrite();
      first.flush.awaitHeld();

      try (var second = Harness.over(game)) {
        TransactionState state = stateOf(second, KEY);
        assertTrue(state.progress() instanceof Progress.Failed, state.toString());
        assertEquals(FailureCode.STOPPED, failedOf(state).failure().code());
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      }
    } finally {
      first.close();
    }
  }

  /// The disk answers the flush after the cut. The cut took the done line off the file and nothing
  /// else, so the failed line lands whole where the done line was and the restart reads the failure
  /// the client was told.
  @Test
  void aFlushThatAnswersAfterTheCutLeavesTheFailedLineAsTheLastLine() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.stallingAfter(game, Duration.ofMillis(100));
    try {
      first.post(request);
      game.tick();
      game.tick();
      game.awaitQueued();
      first.flush.holdNext();
      game.tick();
      first.flush.awaitHeld();
      game.tickUntil(() -> ended(stateOf(first, KEY)));
      first.flush.awaitCutDone();

      first.close();

      try (var second = Harness.over(game)) {
        TransactionState state = stateOf(second, KEY);
        assertTrue(state.progress() instanceof Progress.Failed, state.toString());
        assertEquals(FailureCode.DURABILITY_STALLED, failedOf(state).failure().code());
        assertEquals(TxFixtures.STONE, game.memoryAt(TxFixtures.WORLD, 1, 5, 5));
      }
    } finally {
      first.close();
    }
  }

  /// The same for a done line cut short in the middle of its write: the failed line is not glued
  /// onto its bytes.
  @Test
  void aDoneLineCutShortIsNotFollowedByTheFailedLineGluedOntoItsBytes() throws Exception {
    TransactionRequest request = oneCell();
    var game = TxFixtures.stoneUnder(TxFixtures.game(), request);
    var first = Harness.over(game);
    first.post(request);
    game.tick();
    game.tick();
    game.awaitQueued();
    first.flush.tearNext(10);
    game.tickUntil(() -> ended(stateOf(first, KEY)));
    first.close();

    try (var second = Harness.over(game)) {
      assertEquals(FailureCode.FAULT, failedOf(stateOf(second, KEY)).failure().code());
    }
  }
}
