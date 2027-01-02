package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.command.ChunkGaps;
import org.assemblyengine.engine.command.FetchedSnapshot;
import org.assemblyengine.engine.command.Region;
import org.assemblyengine.engine.command.TileFetch;
import org.assemblyengine.engine.command.TileListener;
import org.assemblyengine.engine.command.TileProgress;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what a tiled fetch does beyond the cases of the contract: that each tile is stored and
/// journaled before the next frame is read, that the time allowed for a line is counted from each
/// line and not from the request, that a resume across a mod update that gave the tiles biomes
/// starts from the first tile, that an answer that refuses the request is mapped as any refusal,
/// and that the fetch releases its lock and keeps the interrupt of a caller that is stopped.
class TiledFetchTest {
  private static final String KEY = "c3RvcmUta2V5LWZvci1maXh0dXJlcw==";
  private static final String PLAINS =
      "\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},";
  // The time for a line in a test that expects the stream to go through: long enough for a loaded
  // agent to connect and send the request, which the first line counts.
  private static final Duration IDLE = Duration.ofSeconds(2);
  // The time for a line in a test that expects it to run out, where being slow cannot fail it.
  private static final Duration SHORT = Duration.ofMillis(400);
  private static final byte[] INFO = info("0.2.0");

  @TempDir Path site;

  // ---- storing

  @Test
  void aStreamOfThreeFramesIsStoredAsTilesAndListedByTheManifestInKeyOrder() throws Exception {
    byte[][] frames = {frame(0, 200, true), frame(2, 100, true), frame(4, 300, true)};
    try (StreamingMod mod = mod(complete(frames))) {
      var reached = new ArrayList<TileProgress>();

      Outcome<String> outcome = fetch(mod, reached, false, 0, 2, 4);

      String manifest = ((Outcome.Done<String>) outcome).value();
      assertEquals(List.of("GET /v1/info", "POST /v1/snapshot/stream"), kinds(mod));
      assertEquals(
          Arrays.stream(frames).map(StoreReader::digest).collect(Collectors.toSet()),
          StoredNames.files(site.resolve(".ae/snapshots")).stream()
              .map(this::digestOf)
              .collect(Collectors.toSet()));
      JsonObject listed = json(site.resolve(manifest));
      assertEquals(new JsonInteger(100), listed.members().get("tick"));
      assertEquals(3, ((JsonArray) listed.members().get("tiles")).elements().size());
      assertFalse(
          Files.exists(site.resolve(".ae/fetches").resolve(requestDigest(0, 2, 4) + ".json")));
      assertEquals(List.of(1, 2, 3), reached.stream().map(TileProgress::done).toList());
      assertEquals(
          List.of(false, false, false), reached.stream().map(TileProgress::reused).toList());
    }
  }

  @Test
  void eachTileIsStoredAndJournaledBeforeTheFrameAfterItIsRead() throws Exception {
    byte[][] frames = {frame(0, 200, true), frame(2, 100, true), frame(4, 300, true)};
    try (StreamingMod mod = mod(complete(frames)).pausing(150)) {
      var journaled = new ArrayList<Integer>();
      var stored = new ArrayList<Boolean>();
      Path journal = site.resolve(".ae/fetches").resolve(requestDigest(0, 2, 4) + ".json");

      fetchWith(
          mod,
          progress -> {
            try {
              stored.add(Files.exists(site.resolve(progress.path())));
              journaled.add(count(json(journal), "stored"));
            } catch (IOException e) {
              throw new AssertionError(e);
            }
          },
          false,
          0,
          2,
          4);

      assertEquals(List.of(true, true, true), stored);
      assertEquals(List.of(1, 2, 3), journaled);
    }
  }

  @Test
  void aFrameThatBreaksARuleEndsTheFetchAndStoresNothingOfItOrAfterIt() throws Exception {
    byte[] bad = frame(2, 100, false);
    try (StreamingMod mod = mod(complete(frame(0, 200, true), bad, frame(4, 300, true)))) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0, 2, 4);

      assertEquals(List.of(Cause.INVALID_MEMBERS), causes(outcome), "an ok chunk without biomes");
      assertEquals(1, StoredNames.files(site.resolve(".ae/snapshots")).size());
      assertTrue(
          Files.exists(site.resolve(".ae/fetches").resolve(requestDigest(0, 2, 4) + ".json")));
      assertFalse(Files.exists(site.resolve(".ae/manifests")));
    }
  }

  @Test
  void aFetchIntoASiteWithNoStoreMakesTheStoreAndItsThreeLockFilesAndReleasesItsLock()
      throws Exception {
    try (StreamingMod mod = mod(complete(frame(0, 200, true)))) {
      fetch(mod, new ArrayList<>(), false, 0);

      try (Stream<Path> entries = Files.list(site.resolve(".ae/snapshots"))) {
        assertEquals(
            List.of(".fetch.lock", ".plan.lock", ".prune.lock"),
            entries
                .map(file -> file.getFileName().toString())
                .filter(name -> name.startsWith("."))
                .sorted()
                .toList());
      }
      assertFalse(LockHolder.held(site.resolve(".ae/snapshots/.fetch.lock")));
    }
  }

  // ---- resuming

  @Test
  void aResumedFetchAsksOnlyForTheTilesItDoesNotHoldAndTellsOfTheOnesItReused() throws Exception {
    byte[] first = frame(0, 200, true);
    byte[] second = frame(2, 100, true);
    byte[] third = frame(4, 300, true);
    lay(first);
    lay(second);
    journal(0, 2, 4, first, second);
    try (StreamingMod mod = mod(complete(third))) {
      var reached = new ArrayList<TileProgress>();

      Outcome<String> outcome = fetch(mod, reached, true, 0, 2, 4);

      assertInstanceOf(Outcome.Done.class, outcome);
      assertArrayEquals(boxes(4), asked(mod));
      assertEquals(List.of(true, true, false), reached.stream().map(TileProgress::reused).toList());
      assertEquals(
          List.of(new Region(0, 0, 1, 1), new Region(2, 0, 1, 1), new Region(4, 0, 1, 1)),
          reached.stream().map(TileProgress::tile).toList());
    }
  }

  @Test
  void theChunksWithoutBlocksAreCountedOverTheTilesReusedAndReceived() throws Exception {
    byte[] first = unsafeFrame(0, 200);
    lay(first);
    journal(0, 2, 4, first);
    try (StreamingMod mod = mod(complete(unsafeFrame(2, 100), frame(4, 300, true)))) {
      var fetched = (Outcome.Done<FetchedSnapshot>) fetchCounted(mod, _ -> {}, true, IDLE, 0, 2, 4);

      assertEquals(new ChunkGaps(3, 0, 0, 2), fetched.value().gaps());
    }
  }

  @Test
  void aResumedFetchThatFindsReusedTilesWithoutBiomesStartsFromTheFirstTile() throws Exception {
    byte[] oldFirst = frame(0, 200, false);
    byte[] oldSecond = frame(2, 100, false);
    lay(oldFirst);
    lay(oldSecond);
    journal(0, 2, 4, oldFirst, oldSecond);
    byte[][] fresh = {frame(0, 400, true), frame(2, 500, true), frame(4, 600, true)};
    try (StreamingMod mod = mod(complete(fresh))) {
      var reached = new ArrayList<TileProgress>();

      Outcome<String> outcome = fetch(mod, reached, true, 0, 2, 4);

      String manifest = ((Outcome.Done<String>) outcome).value();
      assertArrayEquals(boxes(0, 2, 4), asked(mod), "every box is asked for again");
      assertEquals(
          List.of(false, false, false), reached.stream().map(TileProgress::reused).toList());
      JsonArray tiles = (JsonArray) json(site.resolve(manifest)).members().get("tiles");
      assertEquals(
          Arrays.stream(fresh).map(frame -> new JsonString(StoreReader.digest(frame))).toList(),
          tiles.elements().stream()
              .map(tile -> ((JsonObject) tile).members().get("digest"))
              .toList());
      // The tiles of the earlier fetch stay in the store for a prune to remove.
      assertTrue(
          Files.exists(site.resolve(".ae/snapshots/" + StoreReader.digest(oldFirst) + ".json")));
      assertTrue(
          Files.exists(site.resolve(".ae/snapshots/" + StoreReader.digest(oldSecond) + ".json")));
    }
  }

  @Test
  void oneReusedTileWithoutBiomesMakesTheFetchLetGoOfTheOnesWithThem() throws Exception {
    byte[] with = frame(0, 200, true);
    byte[] without = frame(2, 100, false);
    lay(with);
    lay(without);
    journal(0, 2, 4, with, without);
    try (StreamingMod mod =
        mod(complete(frame(0, 400, true), frame(2, 500, true), frame(4, 600, true)))) {
      var reached = new ArrayList<TileProgress>();

      fetch(mod, reached, true, 0, 2, 4);

      assertArrayEquals(boxes(0, 2, 4), asked(mod));
      assertTrue(reached.stream().noneMatch(TileProgress::reused));
    }
  }

  @Test
  void aReusedTileWithNoOkChunkHasNoBiomesToLackAndIsReusedBesideTilesWithThem() throws Exception {
    byte[] with = frame(0, 200, true);
    byte[] unsafe = unsafeFrame(2, 100);
    lay(with);
    lay(unsafe);
    journal(0, 2, 4, with, unsafe);
    try (StreamingMod mod = mod(complete(frame(4, 300, true)))) {
      var reached = new ArrayList<TileProgress>();

      Outcome<String> outcome = fetch(mod, reached, true, 0, 2, 4);

      assertInstanceOf(Outcome.Done.class, outcome);
      assertArrayEquals(boxes(4), asked(mod));
      assertEquals(List.of(true, true, false), reached.stream().map(TileProgress::reused).toList());
    }
  }

  @Test
  void aFetchThatDoesNotResumeAsksForEveryTileWhateverAJournalLists() throws Exception {
    byte[] first = frame(0, 200, true);
    lay(first);
    journal(0, 2, first);
    try (StreamingMod mod = mod(complete(frame(0, 201, true), frame(2, 100, true)))) {
      var reached = new ArrayList<TileProgress>();

      fetch(mod, reached, false, 0, 2);

      assertArrayEquals(boxes(0, 2), asked(mod));
      assertTrue(reached.stream().noneMatch(TileProgress::reused));
    }
  }

  @Test
  void theJournalOfAResumedFetchThatIsCutOffListsTheReusedTilesAndEveryBox() throws Exception {
    byte[] first = frame(0, 200, true);
    byte[] second = frame(2, 100, true);
    lay(first);
    journal(0, 2, 4, first);
    try (StreamingMod mod = mod(List.of(line(second)))) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), true, 0, 2, 4);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      byte[] expected =
          FetchJournal.write(
              new FetchJournal.Journal(
                  "minecraft:overworld",
                  List.of(box(0), box(2), box(4)),
                  List.of(
                      new FetchJournal.Stored(box(0), StoreReader.digest(first)),
                      new FetchJournal.Stored(box(2), StoreReader.digest(second)))));
      assertArrayEquals(expected, Files.readAllBytes(journalPath(0, 2, 4)));
    }
  }

  @Test
  void aResumeWithNoJournalAsksForEveryBox() throws Exception {
    try (StreamingMod mod = mod(complete(frame(0, 200, true), frame(2, 100, true)))) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), true, 0, 2);

      assertInstanceOf(Outcome.Done.class, outcome);
      assertArrayEquals(boxes(0, 2), asked(mod));
    }
  }

  @Test
  void aJournalEntryOutsideTheRequestIsNotReused() throws Exception {
    byte[] first = frame(0, 200, true);
    byte[] foreign = frame(6, 50, true);
    byte[] second = frame(2, 100, true);
    lay(first);
    lay(foreign);
    journal(new int[] {0, 2}, new int[] {0, 6}, new byte[][] {first, foreign});
    try (StreamingMod mod = mod(complete(second))) {
      var reached = new ArrayList<TileProgress>();

      Outcome<String> outcome = fetch(mod, reached, true, 0, 2);

      String manifest = ((Outcome.Done<String>) outcome).value();
      assertArrayEquals(boxes(2), asked(mod));
      assertEquals(List.of(true, false), reached.stream().map(TileProgress::reused).toList());
      JsonArray tiles = (JsonArray) json(site.resolve(manifest)).members().get("tiles");
      assertEquals(
          List.of(
              new JsonString(StoreReader.digest(first)),
              new JsonString(StoreReader.digest(second))),
          tiles.elements().stream()
              .map(tile -> ((JsonObject) tile).members().get("digest"))
              .toList());
    }
  }

  @Test
  void aManifestThatCannotBeWrittenLeavesTheJournalSoTheFetchCanBeResumed() throws Exception {
    Files.createDirectories(site.resolve(".ae"));
    Files.writeString(site.resolve(".ae/manifests"), "not a directory");
    try (StreamingMod mod = mod(complete(frame(0, 200, true), frame(2, 100, true)))) {
      assertThrows(EngineIoException.class, () -> fetch(mod, new ArrayList<>(), false, 0, 2));

      assertTrue(Files.exists(journalPath(0, 2)));
    }
  }

  // ---- the lock

  @Test
  void
      aFetchIntoASiteWhoseStoreAnotherProcessMakesAfterItBeganStoresNothingWhileThatProcessHoldsTheLock()
          throws Exception {
    // The site has no store when the fetch begins, so the fetch holds no lock until its first
    // tile. A prune in another process takes the lock of the store made meanwhile, and the fetch
    // must wait for it before it writes any file.
    var answer = new CountDownLatch(1);
    try (StreamingMod mod = mod(complete(frame(0, 200, true))).holdingStatusUntil(answer)) {
      var outcome = new AtomicReference<Object>();
      Thread fetching =
          new Thread(() -> {
            try {
              outcome.set(fetchWith(mod, progress -> {}, false, Duration.ofSeconds(60), 0));
            } catch (Throwable e) {
              outcome.set(e);
            }
          });
      fetching.start();
      awaitRequest(mod, "POST /v1/snapshot/stream");
      Path snapshots = site.resolve(".ae/snapshots");
      Files.createDirectories(snapshots);
      for (String lock : List.of(".fetch.lock", ".plan.lock", ".prune.lock")) {
        Files.write(snapshots.resolve(lock), new byte[0]);
      }

      try (LockHolder prune = LockHolder.exclusive(snapshots.resolve(".fetch.lock"))) {
        answer.countDown();
        // The mod answers at once, so the fetch has its first frame and has reached the lock long
        // before this ends.
        TimeUnit.MILLISECONDS.sleep(1_500);

        assertEquals(List.of(), StoredNames.files(snapshots));
        assertTrue(fetching.isAlive());
        prune.release();
      }

      fetching.join(30_000);
      assertInstanceOf(Outcome.Done.class, outcome.get());
      assertEquals(1, StoredNames.files(snapshots).size());
    }
  }

  // ---- the time allowed

  @Test
  void aStreamThatStaysOpenAndSilentIsGivenUpOnAfterTheTimeForOneLineAndKeepsItsTiles()
      throws Exception {
    try (StreamingMod mod =
        mod(List.of(line(frame(0, 200, true))), StreamingMod.Ending.HOLD_OPEN)) {
      long begun = System.nanoTime();

      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, Duration.ofSeconds(1), 0, 2);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      assertTrue(Duration.ofNanos(System.nanoTime() - begun).compareTo(Duration.ofSeconds(10)) < 0);
      assertEquals(1, StoredNames.files(site.resolve(".ae/snapshots")).size());
    }
  }

  @Test
  void aModThatIsSlowToBeginItsAnswerIsGivenUpOnAfterTheTimeForOneLine() throws Exception {
    // The status line comes after 1.5 s, and a line is allowed 400 ms.
    try (StreamingMod mod = mod(complete(frame(0, 200, true))).delayingStatus(1_500)) {
      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, SHORT, 0);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      assertFalse(Files.exists(site.resolve(".ae/manifests")));
    }
  }

  @Test
  void aStatusLineThatNeverComesEndsTheFetchWithinTheTimeForALineAndNotWhenTheModAnswers()
      throws Exception {
    var answer = new CountDownLatch(1);
    try (StreamingMod mod = mod(complete(frame(0, 100, true))).holdingStatusUntil(answer)) {
      long begun = System.nanoTime();

      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, SHORT, 0);
      Duration took = Duration.ofNanos(System.nanoTime() - begun);
      answer.countDown();

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      // The mod answers only after the fetch has returned, and it would wait 60 seconds for that.
      assertTrue(took.compareTo(Duration.ofSeconds(10)) < 0, "the fetch took " + took);
    }
  }

  @Test
  void theTimeForALineRunsFromTheArrivalOfTheLineBeforeEvenWhenTheReaderIsSlow() throws Exception {
    byte[] second = line(frame(2, 200, true));
    byte[] end =
        line("{\"end\":{\"frames\":2,\"outcome\":\"complete\"}}".getBytes(StandardCharsets.UTF_8));
    byte[] tail = Arrays.copyOf(second, second.length + end.length);
    System.arraycopy(end, 0, tail, second.length, end.length);
    // The reader is 800 ms in the first tile, and the second line arrives 1,500 ms after the first.
    // Counted from the arrival of the first the 1,000 ms allowed have run out before the second;
    // counted from when the reader asked for the next line, at 800 ms, they would not have.
    try (StreamingMod mod =
        mod(List.of(line(frame(0, 100, true)), tail), StreamingMod.Ending.CLOSE).pausing(1_500)) {
      Outcome<String> outcome =
          fetchWith(mod, slowOnTheFirstTile(800), false, Duration.ofSeconds(1), 0, 2);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
    }
  }

  @Test
  void aLineThatWaitedBehindAnotherIsTimedFromItsArrival() throws Exception {
    byte[] last = line(frame(6, 400, true));
    byte[] end =
        line("{\"end\":{\"frames\":4,\"outcome\":\"complete\"}}".getBytes(StandardCharsets.UTF_8));
    byte[] tail = Arrays.copyOf(last, last.length + end.length);
    System.arraycopy(end, 0, tail, last.length, end.length);
    List<byte[]> chunks =
        List.of(
            line(frame(0, 100, true)), line(frame(2, 200, true)), line(frame(4, 300, true)), tail);
    // The lines come at 0, 100, 200 and 1,500 ms and the reader is 800 ms in the first tile, so the
    // third line waits behind the second. Counted from its arrival at 200 ms, the 1,000 ms allowed
    // run out at 1,200 ms, before the last line. Counted from when it was handed over, at 800 ms,
    // or from when the reader asked for it, they would run to 1,800 ms.
    try (StreamingMod mod = mod(chunks, StreamingMod.Ending.CLOSE).writingAt(0, 100, 200, 1_500)) {
      Outcome<String> outcome =
          fetchWith(mod, slowOnTheFirstTile(800), false, Duration.ofSeconds(1), 0, 2, 4, 6);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
    }
  }

  @Test
  void aFetchThatRefusesALineClosesTheConnectionSoTheModFindsItsWriteFail() throws Exception {
    byte[] big = new byte[1 << 20];
    Arrays.fill(big, (byte) 'a');
    big[big.length - 1] = '\n';
    var lines = new ArrayList<byte[]>();
    lines.add(" not canonical\n".getBytes(StandardCharsets.UTF_8));
    for (int i = 0; i < 200; i++) {
      lines.add(big);
    }
    try (StreamingMod mod = mod(lines)) {
      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, Duration.ofSeconds(30), 0);

      assertEquals(List.of(Cause.NOT_CANONICAL), causes(outcome));
      assertTrue(mod.awaitClosedByReader(5_000), "the mod went on writing");
    }
  }

  @Test
  void theTimeForTheFirstLineIsCountedFromTheRequestAndNotFromTheStatusLine() throws Exception {
    byte[] line = line(frame(0, 100, true));
    byte[] end =
        line("{\"end\":{\"frames\":1,\"outcome\":\"complete\"}}".getBytes(StandardCharsets.UTF_8));
    byte[] rest = Arrays.copyOfRange(line, line.length / 2, line.length);
    byte[] tail = Arrays.copyOf(rest, rest.length + end.length);
    System.arraycopy(end, 0, tail, rest.length, end.length);
    // The status line comes after 300 ms and the line is whole after 600 ms: 300 ms after the
    // status line, which is inside the 400 ms allowed for a line, but 600 ms after the request.
    List<byte[]> chunks = List.of(Arrays.copyOfRange(line, 0, line.length / 2), tail);
    try (StreamingMod mod =
        mod(chunks, StreamingMod.Ending.CLOSE).delayingStatus(300).pausing(300)) {
      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, SHORT, 0);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      assertFalse(Files.exists(site.resolve(".ae/manifests")));
    }
  }

  @Test
  void aLineThatBeginsBeforeTheTimeRunsOutButEndsAfterItIsNotAWholeLine() throws Exception {
    byte[] line = line(frame(0, 100, true));
    // The first half of the line comes at once and the rest 600 ms later, so no whole line comes
    // within the 400 ms allowed for one.
    List<byte[]> chunks =
        List.of(
            Arrays.copyOfRange(line, 0, line.length / 2),
            Arrays.copyOfRange(line, line.length / 2, line.length));
    try (StreamingMod mod = mod(chunks, StreamingMod.Ending.CLOSE).pausing(600)) {
      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, SHORT, 0);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      assertFalse(Files.exists(site.resolve(".ae/snapshots")));
    }
  }

  // ---- bytes after the end frame

  @Test
  void bytesWithNoLineFeedAfterTheEndFrameAreTrailingWhenTheBodyThenEnds() throws Exception {
    List<byte[]> lines = complete(frame(0, 100, true));
    lines.add("x".getBytes(StandardCharsets.UTF_8));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.CLOSE)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.TRAILING), causes(outcome));
      assertFalse(Files.exists(site.resolve(".ae/manifests")));
    }
  }

  @Test
  void bytesWithNoLineFeedAfterTheEndFrameAreTrailingWhenTheConnectionThenResets()
      throws Exception {
    List<byte[]> lines = complete(frame(0, 100, true));
    lines.add("{\"box\"".getBytes(StandardCharsets.UTF_8));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.BREAK)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.TRAILING), causes(outcome));
      assertFalse(Files.exists(site.resolve(".ae/manifests")));
    }
  }

  @Test
  void bytesWithNoLineFeedAfterTheEndFrameAreTrailingWhenTheBodyThenStaysOpen() throws Exception {
    List<byte[]> lines = complete(frame(0, 100, true));
    lines.add("x".getBytes(StandardCharsets.UTF_8));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.HOLD_OPEN)) {
      Outcome<String> outcome = fetchWith(mod, progress -> {}, false, Duration.ofSeconds(1), 0);

      assertEquals(List.of(Cause.TRAILING), causes(outcome));
    }
  }

  @Test
  void aWholeLineAfterTheEndFrameIsTrailing() throws Exception {
    List<byte[]> lines = complete(frame(0, 100, true));
    lines.add(line("x".getBytes(StandardCharsets.UTF_8)));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.CLOSE)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.TRAILING), causes(outcome));
    }
  }

  @Test
  void bytesWithNoLineFeedBeforeAnyEndFrameLeaveTheStreamUnfinished() throws Exception {
    List<byte[]> lines = new ArrayList<>();
    lines.add(line(frame(0, 100, true)));
    lines.add("{\"end\"".getBytes(StandardCharsets.UTF_8));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.CLOSE)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
    }
  }

  @Test
  void anEndFrameWhoseKeysAreOutOfOrderIsNotCanonical() throws Exception {
    List<byte[]> lines = new ArrayList<>();
    lines.add(line(frame(0, 100, true)));
    lines.add(
        line("{\"end\":{\"outcome\":\"complete\",\"frames\":1}}".getBytes(StandardCharsets.UTF_8)));
    try (StreamingMod mod = mod(lines, StreamingMod.Ending.CLOSE)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.NOT_CANONICAL), causes(outcome));
    }
  }

  @Test
  void theTimeForALineIsCountedFromEachLineAndNotFromTheRequest() throws Exception {
    byte[][] frames = {frame(0, 200, true), frame(2, 100, true), frame(4, 300, true)};
    // Four chunks, each 400 ms after the one before: the stream takes longer than the 1,000 ms
    // allowed for a line, though no line is later than 400 ms.
    try (StreamingMod mod = mod(complete(frames)).pausing(400)) {
      Outcome<String> outcome =
          fetchWith(mod, progress -> {}, false, Duration.ofSeconds(1), 0, 2, 4);

      assertInstanceOf(Outcome.Done.class, outcome);
    }
  }

  @Test
  void aCallerThatIsInterruptedWhileItWaitsForALineIsToldAndKeepsItsInterrupt() throws Exception {
    try (StreamingMod mod =
        mod(List.of(line(frame(0, 200, true))), StreamingMod.Ending.HOLD_OPEN)) {
      var failure = new AtomicReference<Throwable>();
      var interrupted = new AtomicReference<Boolean>();
      var sent = new CountDownLatch(1);
      Thread caller =
          new Thread(() -> {
            try {
              fetchWith(mod, progress -> sent.countDown(), false, Duration.ofSeconds(60), 0, 2);
            } catch (Throwable e) {
              failure.set(e);
            }
            interrupted.set(Thread.currentThread().isInterrupted());
          });
      caller.start();
      assertTrue(sent.await(30, TimeUnit.SECONDS));

      caller.interrupt();
      caller.join(30_000);

      EngineIoException told = assertInstanceOf(EngineIoException.class, failure.get());
      assertInstanceOf(InterruptedIOException.class, told.getCause());
      assertTrue(interrupted.get());
    }
  }

  @Test
  void aConnectionThatBreaksAfterTheEndFrameDoesNotUndoAStreamThatEndedAsItShould()
      throws Exception {
    byte[][] frames = {frame(0, 200, true), frame(2, 100, true)};
    try (StreamingMod mod = mod(complete(frames), StreamingMod.Ending.BREAK)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0, 2);

      assertInstanceOf(Outcome.Done.class, outcome);
    }
  }

  @Test
  void aConnectionThatBreaksBeforeTheEndFrameIsAStreamWithNoEndFrame() throws Exception {
    try (StreamingMod mod = mod(List.of(line(frame(0, 200, true))), StreamingMod.Ending.BREAK)) {
      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0, 2);

      assertEquals(List.of(Cause.UNFINISHED), causes(outcome));
      assertEquals(1, StoredNames.files(site.resolve(".ae/snapshots")).size());
    }
  }

  // ---- what the mod answers

  @Test
  void aRefusalOfTheStreamRequestIsMappedAsAnyRefusalOfARoute() throws Exception {
    String unknown =
        "{\"code\":\"unknown_dimension\",\"message\":\"The server has no such dimension.\","
            + "\"places\":[{\"parameter\":\"dimension\"}],\"unlisted\":0}";
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, INFO);
      mod.stream(422, List.of(unknown.getBytes(StandardCharsets.UTF_8)), StreamingMod.Ending.CLOSE);

      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.UNKNOWN_DIMENSION), causes(outcome));
      assertEquals(
          Code.SYNC_REFUSED, ((Outcome.Refused<String>) outcome).findings().getFirst().code());
      assertFalse(Files.exists(site.resolve(".ae")));
    }
  }

  @Test
  void aRefusedRequestBecauseItsBodyIsTooLargeIsTheCauseBodyTooLarge() throws Exception {
    String large =
        "{\"code\":\"body_too_large\",\"message\":\"The body is over the limit.\",\"places\":[],"
            + "\"unlisted\":0}";
    try (StreamingMod mod = StreamingMod.start()) {
      mod.info(200, INFO);
      mod.stream(413, List.of(large.getBytes(StandardCharsets.UTF_8)), StreamingMod.Ending.CLOSE);

      Outcome<String> outcome = fetch(mod, new ArrayList<>(), false, 0);

      assertEquals(List.of(Cause.BODY_TOO_LARGE), causes(outcome));
    }
  }

  // ---- helpers

  /// A mod that answers the info of this engine's protocol and streams the lines.
  private static StreamingMod mod(List<byte[]> lines) throws IOException {
    return mod(lines, StreamingMod.Ending.CLOSE);
  }

  private static StreamingMod mod(List<byte[]> lines, StreamingMod.Ending ending)
      throws IOException {
    StreamingMod mod = StreamingMod.start();
    mod.info(200, INFO);
    mod.stream(200, lines, ending);
    return mod;
  }

  /// The lines of a stream of the frames and a complete end frame that counts them.
  private static List<byte[]> complete(byte[]... frames) {
    var lines = new ArrayList<byte[]>();
    for (byte[] frame : frames) {
      lines.add(line(frame));
    }
    String end = "{\"end\":{\"frames\":" + frames.length + ",\"outcome\":\"complete\"}}";
    lines.add(line(end.getBytes(StandardCharsets.UTF_8)));
    return lines;
  }

  /// A listener that spends this long on the first tile it is told of, as a reader does that is
  /// slow to store it, and none on the others.
  private static TileListener slowOnTheFirstTile(long milliseconds) {
    var first = new AtomicBoolean(true);
    return progress -> {
      if (first.getAndSet(false)) {
        try {
          TimeUnit.MILLISECONDS.sleep(milliseconds);
        } catch (InterruptedException _) {
          Thread.currentThread().interrupt();
        }
      }
    };
  }

  private static byte[] line(byte[] bytes) {
    byte[] line = Arrays.copyOf(bytes, bytes.length + 1);
    line[bytes.length] = '\n';
    return line;
  }

  private Outcome<String> fetch(
      StreamingMod mod, List<TileProgress> reached, boolean resume, int... at) throws Exception {
    return fetchWith(mod, reached::add, resume, at);
  }

  private Outcome<String> fetchWith(
      StreamingMod mod, TileListener listener, boolean resume, int... at) throws Exception {
    return fetchWith(mod, listener, resume, IDLE, at);
  }

  private Outcome<String> fetchWith(
      StreamingMod mod, TileListener listener, boolean resume, Duration idle, int... at)
      throws Exception {
    return fetchCounted(mod, listener, resume, idle, at).map(FetchedSnapshot::path);
  }

  private Outcome<FetchedSnapshot> fetchCounted(
      StreamingMod mod, TileListener listener, boolean resume, Duration idle, int... at)
      throws Exception {
    Files.writeString(
        site.resolve("servers.json"),
        "{\"main\": {\"key\": \""
            + KEY
            + "\", \"port\": "
            + mod.port()
            + ", \"sandbox\": false, \"sites\": [\""
            + JsonPaths.inString(site.toString())
            + "\"]}}");
    var regions = new ArrayList<Region>();
    for (int cx : at) {
      regions.add(new Region(cx, 0, 1, 1));
    }
    return new SnapshotStore(site)
        .fetchTiles(
            "servers.json",
            "main",
            new TileFetch("minecraft:overworld", regions, resume),
            listener,
            idle);
  }

  /// A frame: the tile at `cx` of one air chunk, with biomes or without.
  private static byte[] frame(int cx, long tick, boolean biomes) {
    String text =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":"
            + cx
            + ",\"cz\":0},\"chunks\":[{"
            + (biomes ? PLAINS : "")
            + "\"chunk\":["
            + cx
            + ",0],\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,4096],"
            + "\"status\":\"ok\"}],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,"
            + "\"tick\":"
            + tick
            + "}";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  /// A frame whose one chunk is `unsafe`, so that it has no cells and no biomes to lack.
  private static byte[] unsafeFrame(int cx, long tick) {
    String text =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":"
            + cx
            + ",\"cz\":0},\"chunks\":[{\"chunk\":["
            + cx
            + ",0],\"status\":\"unsafe\"}],\"dimension\":\"minecraft:overworld\",\"height\":16,"
            + "\"min_y\":0,\"tick\":"
            + tick
            + "}";
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] info(String protocol) {
    try {
      String text =
          Files.readString(
                  Path.of(
                      System.getProperty("assembly.fixtureRoot"),
                      "streamed-fetch",
                      "info",
                      "response.json"))
              .replace("\"protocol\":\"0.2.0\"", "\"protocol\":\"" + protocol + "\"");
      return text.getBytes(StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
  }

  /// Stores the frame in the site as an earlier fetch would have.
  private void lay(byte[] frame) throws IOException {
    Path file = site.resolve(".ae/snapshots").resolve(StoreReader.digest(frame) + ".json");
    Files.createDirectories(file.getParent());
    Files.write(file, frame);
  }

  /// Writes the journal of the fetch of the tiles at `at` that lists the frames as stored, which
  /// are the tiles at the first places.
  private void journal(int first, int second, byte[]... stored) throws IOException {
    journal(new int[] {first, second}, stored);
  }

  private void journal(int first, int second, int third, byte[]... stored) throws IOException {
    journal(new int[] {first, second, third}, stored);
  }

  private void journal(int[] at, byte[][] stored) throws IOException {
    journal(at, Arrays.copyOf(at, stored.length), stored);
  }

  /// Writes the journal of the fetch of the tiles at `at` that lists each frame as stored at the
  /// place `storedAt` gives, which may be a place outside the request.
  private void journal(int[] at, int[] storedAt, byte[][] stored) throws IOException {
    var listed = new ArrayList<FetchJournal.Stored>();
    for (int i = 0; i < stored.length; i++) {
      listed.add(new FetchJournal.Stored(box(storedAt[i]), StoreReader.digest(stored[i])));
    }
    var tiles = new ArrayList<Snapshot.Area>();
    for (int cx : at) {
      tiles.add(box(cx));
    }
    byte[] bytes =
        FetchJournal.write(new FetchJournal.Journal("minecraft:overworld", tiles, listed));
    Path file = site.resolve(".ae/fetches").resolve(requestDigest(at) + ".json");
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  private static Snapshot.Area box(int cx) {
    return new Snapshot.Area(cx, 0, 1, 1);
  }

  private Path journalPath(int... at) {
    return site.resolve(".ae/fetches").resolve(requestDigest(at) + ".json");
  }

  /// Waits, for at most 30 seconds, until the mod has received the request.
  private static void awaitRequest(StreamingMod mod, String line) throws InterruptedException {
    for (int waited = 0; waited < 3_000; waited++) {
      if (kinds(mod).contains(line)) {
        return;
      }
      TimeUnit.MILLISECONDS.sleep(10);
    }
    throw new AssertionError("the mod received no " + line);
  }

  private static String requestDigest(int... at) {
    return StoreReader.digest(boxes(at));
  }

  /// The body of the stream request as the boxes at `at` would be sent.
  private static byte[] boxes(int... at) {
    var tiles = new ArrayList<Snapshot.Area>();
    for (int cx : at) {
      tiles.add(box(cx));
    }
    return RegionTiles.request("minecraft:overworld", tiles);
  }

  private static byte[] asked(StreamingMod mod) {
    return mod.streamRequests().getFirst();
  }

  private static List<String> kinds(StreamingMod mod) {
    return mod.requests().stream()
        .map(request -> request.substring(0, request.indexOf('\n')))
        .toList();
  }

  private static List<Cause> causes(Outcome<String> outcome) {
    return ((Outcome.Refused<String>) outcome).findings().stream().map(Finding::cause).toList();
  }

  private String digestOf(Path file) {
    String name = file.getFileName().toString();
    return name.substring(0, name.length() - ".json".length());
  }

  private static JsonObject json(Path file) throws IOException {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
  }

  private static int count(JsonObject object, String member) {
    return ((JsonArray) object.members().get(member)).elements().size();
  }
}
