package org.assemblyengine.engine.index;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.store.ForcedFileSystem;
import org.assemblyengine.engine.store.LockHolder;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the lock and the commit point of a change: what is staged, what `pending.json` names, and
/// that completing a change a stop left half made is idempotent, and the change of an acceptance of
/// drift.
class IndexFilesTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String CHUNK = "minecraft/overworld/r.0.0/c.0.0.own";

  @TempDir Path site;

  private StoredReceipt applied;
  private PlanReading.Accepted plan;

  /// Closing a second channel can drop the first process lock even if the JVM rejects the overlap.
  @Test
  void rejectsAliasesWithoutDroppingTheFirstLock() throws IOException, InterruptedException {
    var file = site.resolve(".ae/index/lock");
    var alias = Files.createSymbolicLink(site.resolve("alias"), site);
    try (var _ = IndexFiles.lock(site)) {
      assertThrows(OverlappingFileLockException.class, () -> IndexFiles.lock(alias));
      assertTrue(LockHolder.exclusivelyHeld(file));
    }
    assertFalse(LockHolder.held(file));
  }

  // A done apply receipt of two cells, and the plan that owns them.
  private void doneApply() throws IOException {
    doneApply("minecraft:overworld");
  }

  private void doneApply(String dimension) throws IOException {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    var unit =
        List.of(
            new Cell(new Position(0, 0, 0), air, stone),
            new Cell(new Position(1, 0, 0), air, stone));

    ReceiptStore.RequestBuilder request =
        id -> new TransactionRequest(PLAN + ":" + id, dimension, 1728600, Map.of(), List.of(unit));

    applied = IndexSites.done(site, PLAN, request);
    plan = IndexSites.plan(PLAN, new ReceiptStore(site).request(applied), "floor");
  }

  private IndexChange merge() {
    return IndexChange.merge(
        new IndexView(false, IndexManifest.empty(), new TreeMap<>(), List.of()),
        applied,
        IndexSites.unstaged(plan));
  }

  private List<StoredReceipt> receipts() throws IOException {
    return ((Reading.Accepted<List<StoredReceipt>>) new ReceiptStore(site).read()).value();
  }

  private void write(String path, byte[] bytes) throws IOException {
    Path file = site.resolve(path);

    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  private EngineFault pendingFault(String json) throws IOException {
    byte[] staged = "staged manifest".getBytes(StandardCharsets.UTF_8);
    byte[] installed = "installed manifest".getBytes(StandardCharsets.UTF_8);
    String stagedPath = ".ae/index/staged/" + digits(staged);
    byte[] pending = json.getBytes(StandardCharsets.UTF_8);

    write(stagedPath, staged);
    write("index/manifest.json", installed);
    write(IndexReader.PENDING, pending);

    EngineFault fault;
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      fault =
          assertThrows(
              EngineFault.class,
              () -> IndexFiles.completePending(lock, site, new ReceiptStore(site), List.of()));
    }

    assertArrayEquals(pending, Files.readAllBytes(site.resolve(IndexReader.PENDING)));
    assertArrayEquals(staged, Files.readAllBytes(site.resolve(stagedPath)));
    assertArrayEquals(installed, Files.readAllBytes(site.resolve("index/manifest.json")));

    return fault;
  }

  private static String digits(byte[] bytes) {
    return Fingerprint.of(bytes).text().substring("sha256:".length());
  }

  @Test
  void putsEachFileOfTheChangeInTheIndexAndGivesTheReceiptTheManifestsFingerprint()
      throws IOException {
    doneApply();

    IndexChange change = merge();

    StoredReceipt merged = IndexSites.merge(site, applied, plan);

    byte[] manifest = change.manifest().bytes();

    assertArrayEquals(manifest, Files.readAllBytes(site.resolve("index/manifest.json")));
    assertArrayEquals(
        ChunkFile.write(change.chunks().get(CHUNK)),
        Files.readAllBytes(site.resolve("index/" + CHUNK)));
    assertEquals(Optional.of(Fingerprint.of(manifest).text()), merged.indexAfter());
    // Nothing is left pending or staged, and the lock file stays.
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    try (var staged = Files.list(site.resolve(".ae/index/staged"))) {
      assertEquals(0, staged.count());
    }
    assertTrue(Files.exists(site.resolve(".ae/index/lock")));
  }

  @Test
  void theFirstChunkOfANestedDimensionSurvivesPowerLoss() throws IOException {
    doneApply("wilds:deep/forests/lower");
    // Start with a durable index root so the failure isolates the chunk's new ancestors.
    Files.createDirectory(site.resolve(IndexReader.INDEX));
    var disk = new ForcedFileSystem(site);

    try (IndexFiles.Lock lock = IndexFiles.lock(site, disk)) {
      IndexFiles.commit(lock, site, new ReceiptStore(site), receipts(), merge());
    }

    assertDurableIndex(disk);
  }

  @Test
  void replayMakesAlreadyPresentChunkDirectoriesDurable() throws IOException {
    doneApply("wilds:deep/forests/lower");
    IndexSites.leavePendingMerge(site, applied, plan);
    var disk = new ForcedFileSystem(site);
    Files.createDirectories(site.resolve("index/wilds/deep/forests/lower/r.0.0"));

    try (IndexFiles.Lock lock = IndexFiles.lock(site, disk)) {
      IndexFiles.completePending(lock, site, new ReceiptStore(site), receipts());
    }

    assertDurableIndex(disk);
  }

  @Test
  void aCutBeforeForcingAChunkAncestorLeavesAReplayableJournalAndUnindexedReceipt()
      throws IOException {
    doneApply("wilds:deep/forests/lower");
    var disk = new ForcedFileSystem(site);
    disk.cutBefore(site.resolve("index/wilds/deep/forests")::equals);

    try (IndexFiles.Lock lock = IndexFiles.lock(site, disk)) {
      assertThrows(
          ForcedFileSystem.PowerCut.class,
          () -> IndexFiles.commit(lock, site, new ReceiptStore(site), receipts(), merge()));
    }
    assertEquals(Optional.empty(), receipts().getFirst().indexAfter());

    Path recovered = disk.recoverInto(site.resolve("recovered"));
    assertTrue(Files.exists(recovered.resolve(IndexReader.PENDING)));
    try (IndexFiles.Lock lock = IndexFiles.lock(recovered)) {
      IndexFiles.settled(lock, recovered, new ReceiptStore(recovered));
    }
    assertFalse(Files.exists(recovered.resolve(IndexReader.PENDING)));
    assertEquals(2, IndexSites.view(recovered).recordCount());
  }

  @Test
  void replayMakesAnAlreadyRenamedReceiptDurableBeforeClearingTheJournal() throws IOException {
    doneApply();
    IndexSites.leavePendingMerge(site, applied, plan);
    var disk = new ForcedFileSystem(site);
    var store = new ReceiptStore(site);
    store.markIndexed(applied, Fingerprint.of(merge().manifest().bytes()).text());
    // Model a stop after the receipt rename, with its bytes forced but its new entry volatile.
    disk.force(site.resolve("receipts/" + applied.id() + "/receipt.json"));

    try (IndexFiles.Lock lock = IndexFiles.lock(site, disk)) {
      IndexFiles.completePending(lock, site, store, receipts());
    }

    Path recovered = disk.recoverInto(site.resolve("recovered"));
    assertFalse(Files.exists(recovered.resolve(IndexReader.PENDING)));
    assertEquals(2, IndexSites.view(recovered).recordCount());
  }

  private void assertDurableIndex(ForcedFileSystem disk) throws IOException {
    Path recovered = disk.recoverInto(site.resolve("recovered"));
    // ReceiptStore forces its own replacement, outside the modeled index writer.
    List<StoredReceipt> committed = receipts();
    assertTrue(committed.getFirst().indexAfter().isPresent());
    assertFalse(Files.exists(recovered.resolve(IndexReader.PENDING)));
    switch (IndexReader.whole(recovered, committed)) {
      case Reading.Accepted<IndexView> accepted -> assertEquals(2, accepted.value().recordCount());
      case Reading.Refused<IndexView> refused -> throw new AssertionError(refused.refusal());
    }
  }

  @Test
  void completesAChangeAStopLeftAfterPendingJsonAndAgainWithTheSameResult() throws IOException {
    doneApply();

    IndexChange change = merge();
    byte[] manifest = change.manifest().bytes();
    byte[] chunk = ChunkFile.write(change.chunks().get(CHUNK));
    String after = Fingerprint.of(manifest).text();
    byte[] pending =
        ("{\"after\":\""
                + after
                + "\",\"files\":{\"manifest.json\":\""
                + after
                + "\",\""
                + CHUNK
                + "\":\""
                + Fingerprint.of(chunk).text()
                + "\"},\"receipt\":\""
                + applied.id()
                + "\"}")
            .getBytes(StandardCharsets.UTF_8);

    // A stop after `pending.json` reached its place: the files are staged, none is in the index.
    write(".ae/index/staged/" + digits(manifest), manifest);
    write(".ae/index/staged/" + digits(chunk), chunk);
    write(".ae/index/pending.json", pending);

    List<StoredReceipt> first;
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      first = IndexFiles.completePending(lock, site, new ReceiptStore(site), receipts());
    }

    byte[] receiptBytes =
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json"));
    // A stop after the receipt gained its `index` and before `pending.json` went: completing again
    // writes the same bytes and adds no second `index`.
    write(".ae/index/staged/" + digits(manifest), manifest);
    write(".ae/index/staged/" + digits(chunk), chunk);
    write(".ae/index/pending.json", pending);

    List<StoredReceipt> second;
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      second = IndexFiles.completePending(lock, site, new ReceiptStore(site), receipts());
    }

    assertEquals(first, second);
    assertEquals(Optional.of(after), second.getFirst().indexAfter());
    assertArrayEquals(
        receiptBytes,
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json")));
    assertArrayEquals(manifest, Files.readAllBytes(site.resolve("index/manifest.json")));
    assertArrayEquals(chunk, Files.readAllBytes(site.resolve("index/" + CHUNK)));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertEquals(2, IndexSites.view(site).recordCount());
  }

  @Test
  void keepsCanonicalJsonFaultTextWithoutTheSchemaPrefix() throws IOException {
    String json = "{\"after\":\"sha256:" + "a".repeat(64) + "\",\"files\":{}}\n";
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    ReadResult.Refused refused = (ReadResult.Refused) CanonicalJson.read(bytes);

    EngineFault fault = pendingFault(json);

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(refused.reason(), fault.getMessage());
    assertEquals(
        "the bytes are not the canonical bytes of their value, they first differ at byte 94",
        fault.getMessage());
  }

  @Test
  void reportsMissingRootMembersBeforeReadingTheAfterFingerprint() throws IOException {
    EngineFault fault = pendingFault("{\"files\":{},\"receipt\":\"bad\"}");

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(".ae/index/pending.json the file must have the member after", fault.getMessage());
  }

  @Test
  void readsTheAfterFingerprintBeforeFilePathsAndReceiptId() throws IOException {
    String json = "{\"after\":\"bad\",\"files\":{\"bad/path\":null},\"receipt\":\"bad\"}";

    EngineFault fault = pendingFault(json);

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(".ae/index/pending.json /after must be a fingerprint", fault.getMessage());
  }

  @Test
  void readsEachFilePathBeforeItsValueAndBeforeTheRequiredManifest() throws IOException {
    String after = "sha256:" + "a".repeat(64);

    EngineFault pathFault =
        pendingFault("{\"after\":\"" + after + "\",\"files\":{\"bad/path\":null}}");

    EngineFault valueFault =
        pendingFault("{\"after\":\"" + after + "\",\"files\":{\"" + CHUNK + "\":1}}");

    assertEquals(
        ".ae/index/pending.json /files/bad~1path is not a path of the index",
        pathFault.getMessage());
    assertEquals(
        ".ae/index/pending.json /files/" + CHUNK.replace("/", "~1") + " must be a string",
        valueFault.getMessage());
  }

  @Test
  void reportsAnInvalidPathBeforeItsInvalidValue() throws IOException {
    String after = "sha256:" + "a".repeat(64);

    EngineFault fault = pendingFault("{\"after\":\"" + after + "\",\"files\":{\"bad/path\":1}}");

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(
        ".ae/index/pending.json /files/bad~1path is not a path of the index", fault.getMessage());
  }

  @Test
  void reportsTheFirstInvalidFilePathInCodePointOrder() throws IOException {
    String after = "sha256:" + "a".repeat(64);

    EngineFault fault =
        pendingFault(
            "{\"after\":\"" + after + "\",\"files\":{\"bad/path\":null,\"worse/path\":null}}");

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(
        ".ae/index/pending.json /files/bad~1path is not a path of the index", fault.getMessage());
  }

  @Test
  void requiresTheManifestBeforeReadingAnOptionalReceiptId() throws IOException {
    String after = "sha256:" + "a".repeat(64);

    EngineFault fault =
        pendingFault("{\"after\":\"" + after + "\",\"files\":{},\"receipt\":\"bad\"}");

    assertEquals("index-pending-is-valid", fault.invariant());
    assertEquals(
        ".ae/index/pending.json the file files must write manifest.json", fault.getMessage());
  }

  @Test
  void keepsPendingJsonAndTheStagedFilesUntilTheReceiptHasItsIndex() throws IOException {
    doneApply();

    IndexChange change = merge();
    Path receiptFile = site.resolve("receipts/" + applied.id() + "/receipt.json");
    byte[] receiptBytes = Files.readAllBytes(receiptFile);
    List<StoredReceipt> before = receipts();

    // A receipt that cannot be given its `index` stops the change after the files are in place.
    Files.delete(receiptFile);

    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      assertThrows(
          EngineIoException.class,
          () -> IndexFiles.commit(lock, site, new ReceiptStore(site), before, change));
    }

    // The index files are in place, and `pending.json` and the staged files stay for the next
    // holder of the lock, so no manifest is left without a receipt that has its `index`.
    assertArrayEquals(
        change.manifest().bytes(), Files.readAllBytes(site.resolve("index/manifest.json")));
    assertTrue(Files.exists(site.resolve(".ae/index/pending.json")));
    try (var staged = Files.list(site.resolve(".ae/index/staged"))) {
      assertEquals(2, staged.count());
    }

    Files.write(receiptFile, receiptBytes);
    List<StoredReceipt> completed;
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      completed = IndexFiles.completePending(lock, site, new ReceiptStore(site), before);
    }
    String after = Fingerprint.of(change.manifest().bytes()).text();

    assertEquals(Optional.of(after), completed.getFirst().indexAfter());
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
    assertEquals(2, IndexSites.view(site).recordCount());
  }

  // The acceptance of the merged record of (1, 0, 0), which the snapshot found air.
  private static IndexAcceptance acceptance(String after, String receipt) {
    var air = new Content.Plain("minecraft:air", Map.of());
    var stone = new Content.Plain("minecraft:stone", Map.of());
    return new IndexAcceptance(
        after,
        "minecraft:overworld",
        receipt,
        List.of(
            new IndexAcceptance.Accepted(
                new Position(1, 0, 0), List.of(), "floor", stone, air, "core:base", receipt)),
        "sha256:" + "a".repeat(64),
        1728700);
  }

  @Test
  void anAcceptanceWritesItsFileAndManifestAndGivesNoReceiptAnIndex() throws IOException {
    doneApply();
    StoredReceipt merged = IndexSites.merge(site, applied, plan);
    IndexView view = IndexSites.view(site);
    IndexRecord drifted =
        view.chunks().get(CHUNK).stream()
            .filter(record -> record.x() == 1)
            .findFirst()
            .orElseThrow();
    IndexChange change = IndexChange.accept(view, new TreeMap<>(Map.of(CHUNK, List.of(drifted))));
    byte[] manifest = change.manifest().bytes();
    IndexAcceptance acceptance = acceptance(Fingerprint.of(manifest).text(), merged.id());
    byte[] receiptBytes =
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json"));

    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      IndexFiles.accept(
          lock,
          site,
          new ReceiptStore(site),
          receipts(),
          change,
          IndexAcceptance.path(1),
          acceptance);
    }

    assertArrayEquals(
        acceptance.bytes(), Files.readAllBytes(site.resolve("index/accepted/a-000000000001.json")));
    assertArrayEquals(manifest, Files.readAllBytes(site.resolve("index/manifest.json")));
    // The receipt keeps the `index` its merge gave it.
    assertArrayEquals(
        receiptBytes,
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json")));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));

    IndexView after = IndexSites.view(site);

    assertEquals(List.of(acceptance), after.acceptances());
    assertEquals(1, after.recordCount());

    // An acceptance whose `after` is another manifest's is a fault of the caller.
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      assertThrows(
          EngineFault.class,
          () ->
              IndexFiles.accept(
                  lock,
                  site,
                  new ReceiptStore(site),
                  receipts(),
                  change,
                  IndexAcceptance.path(2),
                  acceptance("sha256:" + "b".repeat(64), merged.id())));
    }
  }

  @Test
  void completesAPendingChangeWithNoReceiptAndGivesNoReceiptAnIndex() throws IOException {
    doneApply();

    IndexSites.merge(site, applied, plan);
    List<StoredReceipt> before = receipts();
    IndexView view = IndexSites.view(site);
    IndexChange change =
        IndexChange.accept(view, new TreeMap<>(Map.of(CHUNK, view.chunks().get(CHUNK))));
    byte[] manifest = change.manifest().bytes();
    String after = Fingerprint.of(manifest).text();
    byte[] acceptance = acceptance(after, applied.id()).bytes();
    byte[] pending =
        ("{\"after\":\""
                + after
                + "\",\"files\":{\"accepted/a-000000000001.json\":\""
                + Fingerprint.of(acceptance).text()
                + "\",\"manifest.json\":\""
                + after
                + "\",\""
                + CHUNK
                + "\":null}}")
            .getBytes(StandardCharsets.UTF_8);
    byte[] receiptBytes =
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json"));

    // A stop after `pending.json` of an acceptance reached its place.
    write(".ae/index/staged/" + digits(manifest), manifest);
    write(".ae/index/staged/" + digits(acceptance), acceptance);
    write(".ae/index/pending.json", pending);

    List<StoredReceipt> completed;
    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      completed = IndexFiles.completePending(lock, site, new ReceiptStore(site), receipts());
    }

    assertEquals(before, completed);
    assertArrayEquals(
        receiptBytes,
        Files.readAllBytes(site.resolve("receipts/" + applied.id() + "/receipt.json")));
    assertArrayEquals(manifest, Files.readAllBytes(site.resolve("index/manifest.json")));
    assertArrayEquals(
        acceptance, Files.readAllBytes(site.resolve("index/accepted/a-000000000001.json")));
    assertFalse(Files.exists(site.resolve("index/" + CHUNK)));
    assertFalse(Files.exists(site.resolve(".ae/index/pending.json")));
  }

  @Test
  void returnsTheReceiptsAsTheyAreWhenNoChangeIsPending() throws IOException {
    doneApply();

    List<StoredReceipt> receipts = receipts();

    try (IndexFiles.Lock lock = IndexFiles.lock(site)) {
      assertEquals(
          receipts, IndexFiles.completePending(lock, site, new ReceiptStore(site), receipts));
    }

    assertFalse(Files.exists(site.resolve("index")));
  }

  @Test
  void holdsTheLockExclusivelyUntilItIsClosedAndLeavesTheLockFile() throws IOException {
    try (IndexFiles.Lock _ = IndexFiles.lock(site)) {
      // A second take in this process fails rather than sharing the lock.
      assertThrows(OverlappingFileLockException.class, () -> IndexFiles.lock(site));
    }

    try (IndexFiles.Lock _ = IndexFiles.lock(site)) {
      assertTrue(Files.exists(site.resolve(".ae/index/lock")));
    }
    assertTrue(Files.exists(site.resolve(".ae/index/lock")));
  }
}
