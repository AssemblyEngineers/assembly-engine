package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCause;
import org.assemblyengine.engine.command.RollbackOutcome.LeftCell;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.editor.RestorationComparison.At;
import org.assemblyengine.engine.editor.RestorationComparison.Compared;
import org.assemblyengine.engine.editor.RestorationComparison.Query;
import org.assemblyengine.engine.editor.RestorationComparison.Reason;
import org.assemblyengine.engine.editor.RestorationComparison.Receipt;
import org.assemblyengine.engine.editor.RestorationComparison.Unavailable;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.engine.store.TestManifests;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the public comparison using the same saved files as the engine's normal readers.
class RollbackComparisonTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "receipt");
  private static final String PLAN = "p-fa33de085ac59a25";
  private static final String LIVE_PLAN = "p-0d8de32b011a9134";
  private static final String STAGED_PLAN = "p-1642bd70e9e7f1b2";
  private static final String SERVER = "sandbox";
  private static final String OVERWORLD = "minecraft:overworld";
  private static final String APPLY = "r-000000000001";
  private static final String ROLLBACK = "r-000000000002";
  private static final long FINISHED = 1_728_103;
  private static final String MISSING = "0".repeat(64);
  private static final String INDEX = Fingerprint.of(new byte[0]).text();
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());

  @TempDir Path site;

  @Test
  void comparesOnlySentBlockStatesAndCountsPositionsLeft() throws IOException {
    copyReceipts("live-rolled-back-left");
    Receipt receipt = claim(ROLLBACK, APPLY);
    var image = new WorldImage(tile(OVERWORLD, 0, FINISHED, AIR));
    image.set(
        new Position(0, 0, 0),
        new Content.Plain(
            "minecraft:chest",
            Map.of("facing", "north", "type", "single", "waterlogged", "false")));
    image.set(new Position(1, 0, 0), STONE);
    image.set(new Position(2, 0, 0), STONE);
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 2, 0, 1, List.of()),
        compare(LIVE_PLAN, "live", save(image.snapshot(FINISHED)), receipt));

    image.set(new Position(3, 0, 0), STONE);
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 2, 1, 1, List.of(new At(3, 0, 0))),
        compare(LIVE_PLAN, "live", save(image.snapshot(FINISHED)), receipt));
  }

  @Test
  void samplesAtMostEightDifferencesInRollbackRequestOrder() throws IOException {
    copyReceipts("rolled-back-fewer-changed");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, STONE));
    var examples = IntStream.range(0, 8).mapToObj(i -> new At(15 - i, 0, 15)).toList();
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 256, 256, 0, examples),
        compare(PLAN, SERVER, snapshot, receipt));
  }

  @Test
  void usesEachRecordedMaskAndTheLeastTickOfTheTiledSnapshot() throws IOException {
    String fence = "minecraft:oak_fence";
    var original = new Content.Plain(fence, Map.of("east", "false"));
    var settled = new Content.Plain(fence, Map.of("east", "true"));
    var a = new Cell(new Position(-1, 0, 0), original, STONE);
    var b = new Cell(new Position(16, 0, 0), AIR, STONE);
    Receipt first = reverse(a, Map.of(fence, new Mask(List.of("east"), List.of(), List.of())));
    Receipt second = reverse(b, Map.of());
    Snapshot west = tile(OVERWORLD, -1, FINISHED, settled);
    Snapshot east = tile(OVERWORLD, 1, FINISHED + 1, STONE);
    String snapshot = TestManifests.store(site, List.of(west, east));

    assertEquals(
        new Compared(OVERWORLD, FINISHED, 2, 1, 0, List.of(new At(16, 0, 0))),
        compare(PLAN, SERVER, snapshot, first, second));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, second, first));

    Snapshot early = tile(OVERWORLD, -1, FINISHED - 1, settled);
    String earlyManifest = TestManifests.store(site, List.of(early, east));
    assertEquals(
        new Unavailable(Reason.EARLY), compare(PLAN, SERVER, earlyManifest, first, second));
  }

  @Test
  void refusesMissingCoverageEvenWhenACoveredCellDiffers() throws IOException {
    var a = new Cell(new Position(0, 0, 0), AIR, STONE);
    var b = new Cell(new Position(16, 0, 0), AIR, STONE);
    Receipt first = reverse(a, Map.of());
    Receipt second = reverse(b, Map.of());
    Snapshot west = tile(OVERWORLD, 0, FINISHED, STONE);
    assertEquals(
        new Unavailable(Reason.COVERAGE), compare(PLAN, SERVER, save(west), first, second));

    var chunk = new SnapshotChunk.Missing(new ChunkPos(1, 0), ChunkStatus.UNSAFE);
    Snapshot east =
        new Snapshot(OVERWORLD, FINISHED, 0, 16, new Snapshot.Area(1, 0, 1, 1), List.of(chunk));
    String tiled = TestManifests.store(site, List.of(west, east));
    assertEquals(new Unavailable(Reason.COVERAGE), compare(PLAN, SERVER, tiled, first, second));
  }

  @Test
  void refusesOverlappingSentAndLeftClaims() throws IOException {
    var a = new Cell(new Position(0, 0, 0), AIR, STONE);
    var b = new Cell(new Position(1, 0, 0), AIR, STONE);
    var store = new ReceiptStore(site);
    StoredReceipt applied = apply(store, a, Map.of());
    var extras =
        new ReceiptStore.RollbackExtras(
            List.of(new LeftCell(0, 0, 0, LeftCause.CHANGED)),
            new ReceiptStore.Review(Optional.empty()));
    StoredReceipt prepared = store.prepareUnsentRollback(applied, SERVER, extras);
    StoredReceipt unsent =
        store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));
    finish(store, applied, unsent);

    Receipt noWrites = claim(unsent.id(), applied.id());
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    Receipt later = reverse(b, Map.of());
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 1, 0, 1, List.of()),
        compare(PLAN, SERVER, snapshot, noWrites, later));
    Receipt overlap = reverse(a, Map.of());
    assertEquals(
        new Unavailable(Reason.OVERLAP), compare(PLAN, SERVER, snapshot, noWrites, overlap));
    assertEquals(
        new Unavailable(Reason.OVERLAP),
        compare(PLAN, SERVER, snapshot, later, reverse(b, Map.of())));
  }

  @Test
  void keepsTheSentCountsAndAddsLeftAtEachSavedTick() throws IOException {
    copyReceipts("staged-rolled-back-live");
    Receipt floor = claim("r-000000000003", ROLLBACK);
    Receipt door = claim("r-000000000004", APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, -16, STONE));
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 1, 0, 0, List.of()),
        compare(STAGED_PLAN, "live", snapshot, floor));
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 1, 0, 2, List.of()),
        compare(STAGED_PLAN, "live", snapshot, floor, door));
    long laterTick = FINISHED + 1;
    String later = save(tile(OVERWORLD, 0, laterTick, -16, STONE));
    assertEquals(
        new Compared(OVERWORLD, laterTick, 1, 0, 2, List.of()),
        compare(STAGED_PLAN, "live", later, floor, door));
    String early = save(tile(OVERWORLD, 0, FINISHED - 1, -16, STONE));
    assertEquals(new Unavailable(Reason.EARLY), compare(STAGED_PLAN, "live", early, floor, door));
  }

  @Test
  void countsAllLeftPositionsWithoutObservingAny() throws IOException {
    copyReceipts("live-rolled-back-all-left");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 1, 0, STONE));
    assertEquals(
        new Compared(OVERWORLD, 0, 0, 0, 3, List.of()),
        compare(LIVE_PLAN, "live", snapshot, receipt));
    String anotherDimension = save(tile("minecraft:the_nether", 1, 0, STONE));
    assertEquals(
        new Unavailable(Reason.DIMENSION), compare(LIVE_PLAN, "live", anotherDimension, receipt));
    Receipt unexpectedRequest = new Receipt(ROLLBACK, APPLY, Optional.of("sha256:" + MISSING));
    assertEquals(
        new Unavailable(Reason.RECEIPTS), compare(LIVE_PLAN, "live", snapshot, unexpectedRequest));
  }

  @Test
  void reportsZeroObservedCellsForAnIndexOnlyApplyAndRollback() throws IOException {
    copyReceipts("rolled-back-index-only");
    Receipt receipt = claim("r-000000000004", "r-000000000003");
    String snapshot = save(tile(OVERWORLD, 0, 0, AIR));
    assertEquals(
        new Compared(OVERWORLD, 0, 0, 0, 0, List.of()),
        compare("p-80670d702ac684ec", SERVER, snapshot, receipt));
  }

  @Test
  void refusesUnavailableSnapshotsAndWontTreatAnotherDimensionAsCoverage() throws IOException {
    copyReceipts("rolled-back");
    Receipt receipt = claim(ROLLBACK, APPLY);
    assertEquals(new Unavailable(Reason.SNAPSHOT), compare(PLAN, SERVER, MISSING, receipt));
    String anotherDimension = save(tile("minecraft:the_nether", 0, FINISHED, STONE));
    assertEquals(
        new Unavailable(Reason.DIMENSION), compare(PLAN, SERVER, anotherDimension, receipt));
    String early = save(tile(OVERWORLD, 0, FINISHED - 1, STONE));
    assertEquals(new Unavailable(Reason.EARLY), compare(PLAN, SERVER, early, receipt));

    String changed = save(tile(OVERWORLD, 0, FINISHED, AIR));
    Path file = site.resolve(StoredKind.SNAPSHOT.path(changed));
    Files.write(file, tile(OVERWORLD, 0, FINISHED, STONE).toBytes());
    assertEquals(new Unavailable(Reason.SNAPSHOT), compare(PLAN, SERVER, changed, receipt));
    Files.delete(file);
    Files.createDirectory(file);
    assertEquals(new Unavailable(Reason.UNREADABLE), compare(PLAN, SERVER, changed, receipt));
  }

  @Test
  void refusesWrongReceiptIdentityOrChangedRequestBytes() throws IOException {
    copyReceipts("rolled-back");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    for (Receipt wrong :
        List.of(
            new Receipt(ROLLBACK, APPLY, Optional.of("sha256:" + MISSING)),
            new Receipt(ROLLBACK, APPLY, Optional.empty()),
            new Receipt(ROLLBACK, "r-000000000003", receipt.request()))) {
      assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, wrong));
    }
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, "live", snapshot, receipt));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(LIVE_PLAN, SERVER, snapshot, receipt));
    Path request = requestFile(ROLLBACK);
    Files.writeString(request, Files.readString(request).replace("1728700", "1728701"));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt));
  }

  @Test
  void checksOriginalStatesAgainstTheActualApplyReceipt() throws IOException {
    copyReceipts("rolled-back");
    String original = claim(ROLLBACK, APPLY).request().orElseThrow();
    Path request = requestFile(ROLLBACK);
    Files.writeString(
        request,
        Files.readString(request)
            .replace(
                "\"write\":{\"block\":\"minecraft:air\"",
                "\"write\":{\"block\":\"minecraft:dirt\""));
    Receipt wrong = claim(ROLLBACK, APPLY);
    Path record = request.resolveSibling("receipt.json");
    Files.writeString(
        record, Files.readString(record).replace(original, wrong.request().orElseThrow()));
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, wrong));
  }

  @Test
  void comparesOnTheReversalTargetUsingOnlyItsFinishTick() throws IOException {
    copyReceipts("rolled-back-sandbox-copy");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    var compared = new Compared(OVERWORLD, FINISHED, 256, 1, 0, List.of(new At(0, 0, 0)));
    assertEquals(compared, compare(PLAN, "sandbox-copy", snapshot, receipt));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt));

    Path original = requestFile(APPLY).resolveSibling("receipt.json");
    Files.writeString(
        original,
        Files.readString(original)
            .replace("\"finished_tick\":1728003", "\"finished_tick\":1728203"));
    assertEquals(compared, compare(PLAN, "sandbox-copy", snapshot, receipt));
  }

  @Test
  void acceptsAnOriginalResultWithoutARecordedRequestFingerprint() throws IOException {
    copyReceipts("rolled-back");
    Path originalRequest = requestFile(APPLY);
    Path original = originalRequest.resolveSibling("receipt.json");
    String fingerprint = Fingerprint.of(Files.readAllBytes(originalRequest)).text();
    Files.writeString(
        original,
        Files.readString(original)
            .replace(",\"request\":\"" + fingerprint + "\",\"state\"", ",\"state\""));
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    assertEquals(
        new Compared(OVERWORLD, FINISHED, 256, 1, 0, List.of(new At(0, 0, 0))),
        compare(PLAN, SERVER, snapshot, claim(ROLLBACK, APPLY)));
  }

  @Test
  void requiresTheRollbackResultToIdentifyTheExactRequest() throws IOException {
    copyReceipts("rolled-back");
    Receipt receipt = claim(ROLLBACK, APPLY);
    Path record = requestFile(ROLLBACK).resolveSibling("receipt.json");
    String fingerprint = receipt.request().orElseThrow();
    String saved = Files.readString(record);
    String resultRequest = ",\"request\":\"" + fingerprint + "\",\"state\"";
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    for (String invalid :
        List.of(",\"state\"", ",\"request\":\"sha256:" + MISSING + "\",\"state\"")) {
      Files.writeString(record, saved.replace(resultRequest, invalid));
      assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt));
    }
  }

  /// A server's clients have no apply or rollback to run, and this comparison must not pass off a
  /// rollback that failed, with cells it could not put back, as a restoration to look at.
  @Test
  void comparesNothingForAFailedRollbackThatLeftCells() throws IOException {
    copyReceipts("rollback-failed-not-put-back");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));

    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt));
  }

  @Test
  void requiresTheNamedApplyToBeRolledBack() throws IOException {
    copyReceipts("rollback-interrupted-unmerged");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt));
  }

  @Test
  void requiresBothOwnershipChangesToBeRecorded() throws IOException {
    copyReceipts("rolled-back");
    Receipt receipt = claim(ROLLBACK, APPLY);
    String snapshot = save(tile(OVERWORLD, 0, FINISHED, AIR));
    for (String id : List.of(APPLY, ROLLBACK)) {
      Path record = requestFile(id).resolveSibling("receipt.json");
      String saved = Files.readString(record);
      Files.writeString(record, "{" + saved.substring(saved.indexOf("\"kind\"")));
      assertEquals(new Unavailable(Reason.RECEIPTS), compare(PLAN, SERVER, snapshot, receipt), id);
      Files.writeString(record, saved);
    }
  }

  @Test
  void refusesInvalidClaimsAndKeepsTheValidatedOrder() {
    Receipt first = new Receipt(ROLLBACK, APPLY, Optional.empty());
    Receipt second = new Receipt("r-000000000004", "r-000000000003", Optional.empty());
    var supplied = new ArrayList<>(List.of(first, second));
    var query = new Query(PLAN, SERVER, MISSING, supplied);
    supplied.clear();
    assertEquals(List.of(first, second), query.receipts());

    assertThrows(IllegalArgumentException.class, () -> new Query(PLAN, SERVER, MISSING, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query(PLAN, SERVER, MISSING, Collections.nCopies(Query.MAX_RECEIPTS + 1, first)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query(PLAN, SERVER, MISSING, List.of(first, first)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query(PLAN, SERVER, "sha256:" + MISSING, List.of(first)));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query("p-FA33DE085AC59A25", SERVER, MISSING, List.of(first)));
    assertThrows(IllegalArgumentException.class, () -> new Receipt("r-1", APPLY, Optional.empty()));
    assertThrows(
        IllegalArgumentException.class, () -> new Receipt(ROLLBACK, APPLY, Optional.of(MISSING)));
    assertThrows(IllegalArgumentException.class, () -> new Receipt(APPLY, APPLY, Optional.empty()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Query(PLAN, "Not a server", MISSING, List.of(first)));
  }

  @Test
  void validatesThatTheExampleSampleFitsTheComparedResult() {
    At example = new At(0, 0, 0);
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared(OVERWORLD, FINISHED, 10, 1, 0, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared(OVERWORLD, FINISHED, 10, 2, 0, List.of(example, example)));
    var oversized =
        IntStream.rangeClosed(0, Compared.MAX_EXAMPLES).mapToObj(i -> new At(i, 0, 0)).toList();
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared(OVERWORLD, FINISHED, 10, 9, 0, oversized));
  }

  @Test
  void validatesTheComparedDimensionAndCombinedCount() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared("Overworld", FINISHED, 1, 0, 0, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared("mod:" + "x".repeat(253), FINISHED, 1, 0, 0, List.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> new Compared(OVERWORLD, FINISHED, Integer.MAX_VALUE, 0, 1, List.of()));
    String dimension = "a.mod-1:worlds/level_0";
    assertEquals(
        dimension,
        new Compared(dimension, FINISHED, Integer.MAX_VALUE - 1, 0, 1, List.of()).dimension());
  }

  private RestorationComparison compare(
      String plan, String server, String digest, Receipt... claims) throws IOException {
    return new Engine(site).compareRollback(new Query(plan, server, digest, List.of(claims)));
  }

  private void copyReceipts(String fixture) throws IOException {
    Path from = FIXTURES.resolve(fixture).resolve("receipts");
    try (var paths = Files.walk(from)) {
      for (Path file : paths.filter(Files::isRegularFile).toList()) {
        Path target = site.resolve("receipts").resolve(from.relativize(file));
        Files.createDirectories(target.getParent());
        Files.copy(file, target);
      }
    }
  }

  private Path requestFile(String id) {
    return site.resolve("receipts").resolve(id).resolve("request.json");
  }

  private Receipt claim(String rollback, String apply) throws IOException {
    Path file = requestFile(rollback);
    var fingerprint =
        Files.exists(file)
            ? Optional.of(Fingerprint.of(Files.readAllBytes(file)).text())
            : Optional.<String>empty();
    return new Receipt(rollback, apply, fingerprint);
  }

  private static Snapshot tile(String dimension, int cx, long tick, Content fill) {
    return tile(dimension, cx, tick, 0, fill);
  }

  private static Snapshot tile(String dimension, int cx, long tick, long minY, Content fill) {
    var box = new Snapshot.Area(cx, 0, 1, 1);
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(cx, 0), List.of(fill), List.of(new SnapshotChunk.Run(0, 4096)));
    return new Snapshot(dimension, tick, minY, 16, box, List.of(chunk));
  }

  private String save(Snapshot snapshot) throws IOException {
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Path path = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(path.getParent());
    Files.write(path, bytes);
    return digest;
  }

  private Receipt reverse(Cell cell, Map<String, Mask> masks) throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied = apply(store, cell, masks);
    StoredReceipt prepared = store.prepareRollback(applied, SERVER, FINISHED + 600, Map.of());
    StoredReceipt done = store.complete(prepared, done(prepared, FINISHED));
    finish(store, applied, done);
    return claim(done.id(), applied.id());
  }

  private static StoredReceipt apply(ReceiptStore store, Cell cell, Map<String, Mask> masks)
      throws IOException {
    StoredReceipt prepared =
        store.prepare(
            PLAN,
            SERVER,
            List.of(),
            id ->
                new TransactionRequest(
                    PLAN + ":" + id, OVERWORLD, FINISHED + 600, masks, List.of(List.of(cell))));
    return store.markIndexed(store.complete(prepared, done(prepared, FINISHED - 100)), INDEX);
  }

  private static StoredReceipt.Status.Done done(StoredReceipt receipt, long tick) {
    var request = receipt.sentRequest();
    return new StoredReceipt.Status.Done(
        new TransactionState(
            request.key(),
            new TransactionState.Request.Recorded(request.fingerprint()),
            request.cellCount(),
            request.cellCount(),
            new Progress.Done(tick)));
  }

  private static void finish(ReceiptStore store, StoredReceipt applied, StoredReceipt rollback)
      throws IOException {
    store.markRolledBack(applied, rollback);
    store.markIndexed(rollback, INDEX);
  }
}
