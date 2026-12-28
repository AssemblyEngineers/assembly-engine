package org.assemblyengine.engine.receipt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.RestorationComparison;
import org.assemblyengine.engine.editor.RestorationComparison.At;
import org.assemblyengine.engine.editor.RestorationComparison.Compared;
import org.assemblyengine.engine.editor.RestorationComparison.Query;
import org.assemblyengine.engine.editor.RestorationComparison.Reason;
import org.assemblyengine.engine.editor.RestorationComparison.Receipt;
import org.assemblyengine.engine.editor.RestorationComparison.Unavailable;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the comparison's evidence boundary with the public saved example.
class ScopedRollbackComparisonTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String PLAN = "p-0d8de32b011a9134";
  private static final String RETRIED_PLAN = "p-fa33de085ac59a25";
  private static final String SERVER = "live";
  private static final String DIMENSION = "minecraft:overworld";
  private static final String SNAPSHOT =
      "4dcfc7f221a6a211d44f38f3754c7da0b689da23c63d9f44f2a391ffe39cf3c0";
  private static final String APPLY = ReceiptStore.idOf(1);
  private static final String ROLLBACK = ReceiptStore.idOf(2);
  private static final String NEXT = ReceiptStore.idOf(3);
  private static final Unavailable RECEIPTS = new Unavailable(Reason.RECEIPTS);
  private static final Compared PUBLIC_EXAMPLE =
      new Compared(DIMENSION, 1_728_103, 2, 1, 1, List.of(new At(0, 0, 0)));
  private static final Compared RETRIED_EXAMPLE =
      new Compared(DIMENSION, 1_728_203, 256, 1, 0, List.of(new At(0, 0, 0)));

  @TempDir Path site;

  @Test
  void unrelatedRequestCorruptionDoesNotInvalidateSelectedEvidence() throws IOException {
    Query query = installExample();
    assertEquals(PUBLIC_EXAMPLE, compare(query));

    var store = new ReceiptStore(site);
    StoredReceipt unrelated = appendApply(store);
    assertInstanceOf(Outcome.Done.class, store.checked());
    Files.writeString(requestFile(unrelated.id()), "{");

    assertInstanceOf(Outcome.Refused.class, store.checked());
    assertEquals(PUBLIC_EXAMPLE, compare(query));
  }

  @Test
  void corruptRequestOfEitherSelectedReceiptIsRefused() throws IOException {
    Query query = installExample();
    for (String id : List.of(APPLY, ROLLBACK)) {
      Path file = requestFile(id);
      byte[] checked = Files.readAllBytes(file);
      Files.writeString(file, "{");
      assertEquals(RECEIPTS, compare(query), id);
      Files.write(file, checked);
    }
    assertEquals(PUBLIC_EXAMPLE, compare(query));
  }

  @Test
  void unrelatedCrossReceiptFailureRemainsAGlobalRefusal() throws IOException {
    Query query = installExample();
    var store = new ReceiptStore(site);
    StoredReceipt prepared = appendApply(store);
    StoredReceipt orphan =
        prepared.withStatus(
            new StoredReceipt.Status.RolledBack(ReceiptStoreTestSupport.done(prepared)));
    Files.write(
        receiptFile(orphan.id()), ReceiptFiles.receiptBytes(orphan, ReceiptFiles.Unkept.NONE));

    assertEquals(Cause.INCONSISTENT, ReceiptStoreTestSupport.refusal(store).cause());
    assertEquals(PUBLIC_EXAMPLE, compare(query));
  }

  @Test
  void refusesUnclassifiableReceiptMetadata() throws IOException {
    Query query = installExample();
    StoredReceipt unrelated = appendApply(new ReceiptStore(site));
    Path file = receiptFile(unrelated.id());
    String saved = Files.readString(file);
    for (String invalid :
        List.of(
            saved + "{}",
            saved.replace("\"apply\"", "\"unknown\""),
            saved.replace(unrelated.id(), APPLY),
            saved.replace("\"prepared\"", "\"unknown\""))) {
      Files.writeString(file, invalid);
      assertEquals(RECEIPTS, compare(query), invalid);
    }
    Files.delete(file);
    assertEquals(RECEIPTS, compare(query));

    String afterGap = ReceiptStore.idOf(4);
    Files.move(directory(unrelated.id()), directory(afterGap));
    Files.writeString(receiptFile(afterGap), saved.replace(unrelated.id(), afterGap));
    assertEquals(RECEIPTS, compare(query));
  }

  @Test
  void detectsCompetingReversalsWithoutOpeningTheirRequests() throws IOException {
    Query query = installExample();
    var store = new ReceiptStore(site);
    var scope = store.reversalScope(query.receipts());
    StoredReceipt selected = store.readReversalPair(scope, query.receipts().getFirst()).reversal();
    Files.createDirectory(directory(NEXT));
    Files.createDirectory(requestFile(NEXT));

    writeCompetitor(selected, new StoredReceipt.Status.FailedUnanswered());
    assertEquals(PUBLIC_EXAMPLE, compare(query));

    writeCompetitor(selected, new StoredReceipt.Status.Prepared());
    assertEquals(RECEIPTS, compare(query));

    writeCompetitor(selected, selected.status());
    assertEquals(RECEIPTS, compare(query));

    // Changing the receipt status alone cannot hide a recorded completion.
    Path file = receiptFile(NEXT);
    String done = Files.readString(file);
    Files.writeString(file, done.substring(0, done.lastIndexOf("\"done\"")) + "\"failed\"}");
    assertEquals(RECEIPTS, compare(query));
  }

  @Test
  void refusesCompetingFailureWithoutAFinishedTick() throws IOException {
    Query query = installRetriedRollback();
    var store = new ReceiptStore(site);
    assertInstanceOf(Outcome.Done.class, store.checked());
    assertEquals(RETRIED_EXAMPLE, compare(query));

    ReceiptStoreTestSupport.editReceipt(site, ROLLBACK, "\"finished_tick\":1728101,", "");

    assertEquals(Cause.INVALID_MEMBERS, ReceiptStoreTestSupport.refusal(store).cause());
    assertEquals(RECEIPTS, compare(query));
  }

  @Test
  void acceptsAnsweredAndUnansweredFailuresWithUnreadableRequests() throws IOException {
    Query query = installRetriedRollback();
    Path request = requestFile(ROLLBACK);
    String fingerprint = Fingerprint.of(Files.readAllBytes(request)).text();
    Files.delete(request);
    Files.createDirectory(request);
    assertEquals(RETRIED_EXAMPLE, compare(query));

    // A legacy result still identifies its receipt by key.
    ReceiptStoreTestSupport.editReceipt(
        site, ROLLBACK, ",\"request\":\"" + fingerprint + "\",\"skipped\"", ",\"skipped\"");
    assertEquals(RETRIED_EXAMPLE, compare(query));

    Path unanswered =
        FIXTURES
            .resolve("receipt/rollback-refused/receipts")
            .resolve(ROLLBACK)
            .resolve(ReceiptFiles.RECEIPT);
    Files.copy(unanswered, receiptFile(ROLLBACK), StandardCopyOption.REPLACE_EXISTING);
    assertEquals(RETRIED_EXAMPLE, compare(query));
  }

  @Test
  void refusesACompetingResultForAnotherKeyOrFingerprint() throws IOException {
    Query query = installRetriedRollback();
    Path file = receiptFile(ROLLBACK);
    String saved = Files.readString(file);
    String key = RETRIED_PLAN + ":" + ROLLBACK;
    String otherKey = RETRIED_PLAN + ":" + NEXT;
    ReceiptStoreTestSupport.editReceipt(
        site,
        ROLLBACK,
        ReceiptStoreTestSupport.transactionId(key),
        ReceiptStoreTestSupport.transactionId(otherKey));
    ReceiptStoreTestSupport.editReceipt(site, ROLLBACK, key, otherKey);
    assertCompetingResultRefused(query, "result.key is not the key of the request");

    Files.writeString(file, saved);
    String fingerprint = Fingerprint.of(Files.readAllBytes(requestFile(ROLLBACK))).text();
    ReceiptStoreTestSupport.editReceipt(
        site,
        ROLLBACK,
        "\"" + fingerprint + "\",\"skipped\"",
        "\"" + fingerprint(query) + "\",\"skipped\"");
    assertCompetingResultRefused(query, "result.request is not the receipt's request");
  }

  private void assertCompetingResultRefused(Query query, String reason) throws IOException {
    var refusal = ReceiptStoreTestSupport.refusal(new ReceiptStore(site));
    assertEquals(Cause.INCONSISTENT, refusal.cause());
    assertTrue(refusal.reason().endsWith(reason), refusal.reason());
    assertEquals(RECEIPTS, compare(query));
  }

  @Test
  void refusesConflictingMetadataOnAFailedCompetitor() throws IOException {
    Query query = installRetriedRollback();
    Path file = receiptFile(ROLLBACK);
    String saved = Files.readString(file);
    var store = new ReceiptStore(site);
    for (String invalid :
        List.of(
            "{\"dimension\":\"minecraft:overworld\"," + saved.substring(1),
            saved.replace("\"server\":\"sandbox\",", "\"server\":\"sandbox\",\"stage\":0,"),
            saved.replace("\"kind\":\"rollback\",", "\"kind\":\"rollback\",\"left\":[],"),
            saved.replace("\"server\":", "\"running_water\":[],\"server\":"),
            saved.replace("\"server\":", "\"running_water\":[1,0],\"server\":"))) {
      assertNotEquals(saved, invalid);
      Files.writeString(file, invalid);
      assertEquals(Cause.INVALID_MEMBERS, ReceiptStoreTestSupport.refusal(store).cause());
      assertEquals(RECEIPTS, compare(query), invalid);
    }
  }

  @Test
  void boundsSentAndLeftPositionsBeforeCheckingTheReversal() throws IOException {
    Query query = installExample();
    var comparison = new RollbackComparison(site);
    var limit = new Unavailable(Reason.LIMIT);
    assertEquals(limit, comparison.compare(query, 2));
    assertEquals(PUBLIC_EXAMPLE, comparison.compare(query, 3));

    // Even with matching fingerprints on both records, the shared pair rules reject this undo.
    String request = Files.readString(requestFile(ROLLBACK));
    String wrong =
        request.replace(
            "\"write\":{\"block\":\"minecraft:air\"", "\"write\":{\"block\":\"minecraft:dirt\"");
    assertNotEquals(request, wrong);
    Files.writeString(requestFile(ROLLBACK), wrong);
    Query changed = query();
    Path file = receiptFile(ROLLBACK);
    String saved = Files.readString(file);
    Files.writeString(file, saved.replace(fingerprint(query), fingerprint(changed)));
    assertEquals(limit, comparison.compare(changed, 2));
    assertEquals(RECEIPTS, comparison.compare(changed, 3));
  }

  @Test
  void keepsReceiptIdentityBetweenTheScopeScanAndPairLoad() throws IOException {
    Query query = installExample();
    var store = new ReceiptStore(site);
    var scope = store.reversalScope(query.receipts());
    ReceiptStoreTestSupport.editReceipt(
        site, APPLY, "\"server\":\"live\"", "\"server\":\"sandbox\"");

    assertThrows(Abort.class, () -> store.readReversalPair(scope, query.receipts().getFirst()));
    assertEquals(PUBLIC_EXAMPLE, compare(query));
  }

  @Test
  void theCellStreamMustStillMatchTheCheckedHeader() throws IOException {
    Query query = installExample();
    var store = new ReceiptStore(site);
    var scope = store.reversalScope(query.receipts());
    var pair = store.readReversalPair(scope, query.receipts().getFirst());
    assertEquals(DIMENSION, store.checkReversalPair(pair, 3).orElseThrow().dimension());

    Path file = requestFile(ROLLBACK);
    Files.writeString(file, Files.readString(file).replace("1728600", "1728601"));
    var changed = assertThrows(EngineFault.class, () -> store.cells(pair.reversal()));
    assertEquals("receipt-request-unchanged-since-read", changed.invariant());
  }

  @Test
  void longHistoryReadsNoUnrelatedRequestAndStillFindsTheLastCompetitor() throws IOException {
    Query query = installExample();
    String applied = Files.readString(receiptFile(APPLY));
    String reversed = Files.readString(receiptFile(ROLLBACK));
    int last = 2_050;
    for (int number = 3; number < last; number += 2) {
      String original = ReceiptStore.idOf(number);
      String reversal = ReceiptStore.idOf(number + 1);
      addMetadata(original, applied.replace(APPLY, original));
      addMetadata(reversal, reversed.replace(APPLY, original).replace(ROLLBACK, reversal));
    }

    // Opening even one of the directories in place of request.json would fail the comparison.
    assertEquals(PUBLIC_EXAMPLE, compare(query));
    String tail = ReceiptStore.idOf(last);
    Files.writeString(receiptFile(tail), reversed.replace(ROLLBACK, tail));
    assertEquals(RECEIPTS, compare(query));
  }

  /// Gives a nonselected receipt valid local evidence before a test changes it.
  private static StoredReceipt appendApply(ReceiptStore store) throws IOException {
    var cell =
        new Cell(
            new Position(7, 0, 0),
            new Content.Plain("minecraft:air", Map.of()),
            new Content.Plain("minecraft:stone", Map.of()));
    return store.prepare(
        PLAN,
        SERVER,
        List.of(),
        id ->
            new TransactionRequest(
                PLAN + ":" + id, DIMENSION, 1_728_700, Map.of(), List.of(List.of(cell))));
  }

  /// Makes the competitor's metadata readable even though its request cannot be opened.
  private void writeCompetitor(StoredReceipt template, StoredReceipt.Status status)
      throws IOException {
    var competitor =
        new StoredReceipt(
            NEXT,
            template.kind(),
            template.planId(),
            template.server(),
            template.request(),
            status,
            Optional.empty());
    Files.write(receiptFile(NEXT), ReceiptFiles.receiptBytes(competitor, ReceiptFiles.Unkept.NONE));
  }

  private void addMetadata(String id, String metadata) throws IOException {
    Files.createDirectory(directory(id));
    Files.writeString(receiptFile(id), metadata);
    Files.createDirectory(requestFile(id));
  }

  /// Uses the same receipt and snapshot bytes as the public protocol example.
  private Query installExample() throws IOException {
    installReceipts("live-rolled-back-left", List.of(APPLY, ROLLBACK));
    Path target = site.resolve(StoredKind.SNAPSHOT.path(SNAPSHOT));
    Files.createDirectories(target.getParent());
    Files.copy(FIXTURES.resolve("index/snapshots/" + SNAPSHOT + ".json"), target);
    return query();
  }

  private Query installRetriedRollback() throws IOException {
    installReceipts("rollback-retried", List.of(APPLY, ROLLBACK, NEXT));
    var air = new Content.Plain("minecraft:air", Map.of());
    var chunk =
        new SnapshotChunk.Ok(
            new ChunkPos(0, 0), List.of(air), List.of(new SnapshotChunk.Run(0, 4096)));
    var snapshot =
        new Snapshot(
            DIMENSION,
            RETRIED_EXAMPLE.tick(),
            0,
            16,
            new Snapshot.Area(0, 0, 1, 1),
            List.of(chunk));
    byte[] bytes = snapshot.toBytes();
    String digest = StoreReader.digest(bytes);
    Path target = site.resolve(StoredKind.SNAPSHOT.path(digest));
    Files.createDirectories(target.getParent());
    Files.write(target, bytes);

    String request = Fingerprint.of(Files.readAllBytes(requestFile(NEXT))).text();
    return new Query(
        RETRIED_PLAN, "sandbox", digest, List.of(new Receipt(NEXT, APPLY, Optional.of(request))));
  }

  private void installReceipts(String fixture, List<String> ids) throws IOException {
    Path receipts = FIXTURES.resolve("receipt").resolve(fixture).resolve("receipts");
    Files.createDirectories(site.resolve(ReceiptStore.RECEIPTS));
    for (String id : ids) {
      Path target = Files.createDirectory(directory(id));
      for (String name : List.of(ReceiptFiles.RECEIPT, ReceiptFiles.REQUEST)) {
        Files.copy(receipts.resolve(id).resolve(name), target.resolve(name));
      }
    }
  }

  private Query query() throws IOException {
    String request = Fingerprint.of(Files.readAllBytes(requestFile(ROLLBACK))).text();
    return new Query(
        PLAN, SERVER, SNAPSHOT, List.of(new Receipt(ROLLBACK, APPLY, Optional.of(request))));
  }

  private static String fingerprint(Query query) {
    return query.receipts().getFirst().request().orElseThrow();
  }

  private RestorationComparison compare(Query query) throws IOException {
    return new Engine(site).compareRollback(query);
  }

  private Path directory(String id) {
    return site.resolve(ReceiptStore.RECEIPTS).resolve(id);
  }

  private Path receiptFile(String id) {
    return directory(id).resolve(ReceiptFiles.RECEIPT);
  }

  private Path requestFile(String id) {
    return directory(id).resolve(ReceiptFiles.REQUEST);
  }
}
