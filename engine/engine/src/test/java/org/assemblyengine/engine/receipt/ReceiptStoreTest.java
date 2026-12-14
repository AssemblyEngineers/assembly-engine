package org.assemblyengine.engine.receipt;

import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.PLAN;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.SERVER;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.done;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.editReceipt;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.listing;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.refusal;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.request;
import static org.assemblyengine.engine.receipt.ReceiptStoreTestSupport.transactionId;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Mask;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.TransactionState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the receipt store writes: the ids it allocates, the files of a prepared receipt, the
/// exclusive placing of its directory with both files, the ways a receipt moves, and the rollback
/// receipt built from an apply receipt. What the reader accepts is pinned by the conformance
/// fixtures. Stored files take the permissions the umask gives a plain file.
class ReceiptStoreTest {

  @TempDir Path site;

  @Test
  void stagePreparationKeepsItsInputsAndBuildsTheRequestForItsAllocatedId() throws IOException {
    var store = new ReceiptStore(site);
    var confirm = List.of(new StoredReceipt.ConfirmChunk(1, 2));
    var release = List.of(new StoredReceipt.ConfirmChunk(3, 4));
    var support = new Position(5, 6, 7);
    byte[] review = "review evidence".getBytes(StandardCharsets.UTF_8);
    var builtId = new AtomicReference<String>();

    StoredReceipt prepared =
        store.prepareStage(
            new ReceiptStore.ApplyInputs(
                PLAN, SERVER, confirm, release, List.of(support), Optional.empty()),
            3,
            new ReceiptStore.Review(Optional.of(review)),
            id -> {
              builtId.set(id);
              return request(id);
            });

    assertEquals("r-000000000001", builtId.get());
    assertEquals(PLAN, prepared.planId());
    assertEquals(SERVER, prepared.server());
    assertEquals(
        new StoredReceipt.Kind.Apply(confirm, OptionalInt.of(3), release), prepared.kind());
    assertEquals(request(prepared.id()), store.request(prepared));
    assertTrue(store.hasSupportIn(prepared, Set.of(support)));
    assertTrue(store.holdsReview(prepared));
    assertArrayEquals(
        review,
        Files.readAllBytes(site.resolve("receipts").resolve(prepared.id()).resolve("review.json")));
  }

  @Test
  void walkedMasksRetainEncounterOrderAfterTheVisitorContinues() {
    var masks = new LinkedHashMap<String, Mask>();
    var mask = new Mask(List.of(), List.of(), List.of());
    masks.put("z", mask);
    masks.put("a", mask);
    var walked = new ReceiptStore.Walked("minecraft:overworld", masks);

    masks.clear();
    assertEquals(List.of("z", "a"), new ArrayList<>(walked.masks().keySet()));
    assertThrows(UnsupportedOperationException.class, () -> walked.masks().clear());
  }

  /// A failure in one receipt's files and the metadata it must carry out of the store.
  private record FileFailure(String receipt, String request, Cause cause, String reason) {}

  @Test
  void nestedRefusalsKeepTheirDirectoryCauseReasonAndPlace() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Path directory = site.resolve("receipts").resolve(prepared.id());
    Path receiptFile = directory.resolve("receipt.json");
    Path requestFile = directory.resolve("request.json");
    String receipt = Files.readString(receiptFile, StandardCharsets.UTF_8);
    String request = Files.readString(requestFile, StandardCharsets.UTF_8);

    for (FileFailure failure :
        List.of(
            new FileFailure(
                receipt + "\n", request, Cause.NOT_CANONICAL, "receipt.json is not canonical JSON"),
            new FileFailure(
                receipt, request + "\n", Cause.NOT_CANONICAL, "request.json is not canonical JSON"),
            new FileFailure(
                receipt, "{}", Cause.INVALID_MEMBERS, "request.json is not a transaction request"),
            new FileFailure(
                receipt.replace(prepared.id(), "bad"),
                request,
                Cause.INVALID_MEMBERS,
                "receipt.json /receipt_id must be a receipt id"),
            new FileFailure(
                receipt.substring(0, receipt.length() - 1)
                    + ",\"supports\":[[1,0,0],[0,0,0],[1,0,0]]}",
                request,
                Cause.INVALID_MEMBERS,
                "receipt.json /supports holds each position once"),
            new FileFailure(
                receipt.replace(prepared.id(), "r-000000000002"),
                request,
                Cause.MISNAMED,
                "receipt_id is not the name of the directory"))) {
      Files.writeString(receiptFile, failure.receipt(), StandardCharsets.UTF_8);
      Files.writeString(requestFile, failure.request(), StandardCharsets.UTF_8);
      Refusal actual = refusal(store);

      assertEquals(
          new Refusal(
              failure.cause(),
              "receipts/" + prepared.id() + ": " + failure.reason(),
              Optional.of("receipts")),
          actual);
      assertEquals(
          new Finding.Named(
              Code.APPLY_RECEIPTS,
              failure.cause(),
              new Place.WholeFile("receipts"),
              "receipts/" + prepared.id() + ": " + failure.reason()),
          actual.finding(Code.APPLY_RECEIPTS));
    }
  }

  @Test
  void aSupportMatchStillChecksTheRestOfTheReceiptBytes() throws IOException {
    var store = new ReceiptStore(site);
    var support = new Position(0, -1, 0);
    StoredReceipt prepared =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                PLAN, SERVER, List.of(), List.of(), List.of(support), Optional.empty()),
            ReceiptStoreTestSupport::request);

    assertInstanceOf(Reading.Accepted.class, store.read());
    assertTrue(store.hasSupportIn(prepared, Set.of(support)));

    Path receipt = site.resolve("receipts").resolve(prepared.id()).resolve("receipt.json");
    Files.writeString(
        receipt, Files.readString(receipt, StandardCharsets.UTF_8) + "\n", StandardCharsets.UTF_8);

    EngineFault fault =
        assertThrows(EngineFault.class, () -> store.hasSupportIn(prepared, Set.of(support)));

    assertEquals("receipt-was-read-valid", fault.invariant());
    assertEquals("not_canonical: receipt.json is not canonical JSON", fault.getMessage());
  }

  @Test
  void numbersTheReceiptsFromOneAndWritesBothFilesOfAPreparedReceipt() throws IOException {
    var store = new ReceiptStore(site);

    StoredReceipt first = store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    StoredReceipt second = store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);

    assertEquals("r-000000000001", first.id());
    assertEquals("r-000000000002", second.id());
    assertEquals(
        Stream.of("receipt.json", "request.json").toList(),
        listing(site.resolve("receipts/r-000000000001")));
    // The request on disk is the canonical bytes that are sent, and the receipt names it by
    // fingerprint.
    assertArrayEquals(
        request(first.id()).toBytes(),
        Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json")));
    assertEquals(
        new StoredReceipt.Request.Sent(
            PLAN + ":r-000000000001", 1, 1728600, first.requestFingerprint()),
        first.request());
    assertEquals(request(first.id()), store.request(first));
    // The receipt records the server it is sent to.
    assertEquals(
        "{\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + first.requestFingerprint()
            + "\",\"rollback_order\":[0],\"server\":\"sandbox\",\"state\":\"prepared\"}",
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  // An index-only receipt is written with receipt.json alone,
  // naming the dimension, and goes from prepared to done with no result.
  @Test
  void writesAnIndexOnlyReceiptWithNoRequestFileAndMovesItToDoneWithNoResult() throws IOException {
    var store = new ReceiptStore(site);
    var chunk = new StoredReceipt.ConfirmChunk(0, 0);

    StoredReceipt prepared =
        store.prepareIndexOnly(
            new ReceiptStore.IndexOnlyInputs(
                PLAN, SERVER, "minecraft:overworld", List.of(chunk), List.of(chunk)),
            new ReceiptStore.Review(Optional.empty()));

    assertEquals(List.of("receipt.json"), listing(site.resolve("receipts/r-000000000001")));
    assertEquals(new StoredReceipt.Request.Unsent("minecraft:overworld"), prepared.request());
    assertEquals(
        "{\"confirm_chunks\":[[0,0]],\"dimension\":\"minecraft:overworld\",\"kind\":\"apply\","
            + "\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"release_chunks\":[[0,0]],"
            + "\"server\":\"sandbox\",\"state\":\"prepared\"}",
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8));

    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(Optional.empty()));

    assertEquals(new StoredReceipt.Status.Done(Optional.empty()), done.status());
    assertEquals(new Reading.Accepted<>(List.of(done)), store.read(), "a reader accepts the store");
  }

  // The rollback of an index-only receipt sends no transaction either, and a reader
  // refuses a rollback that does while the receipt it names did not.
  @Test
  void rollsAnIndexOnlyReceiptBackWithAnIndexOnlyReceiptOfTheSameDimension() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt applied =
        store.complete(
            store.prepareIndexOnly(
                new ReceiptStore.IndexOnlyInputs(
                    PLAN, SERVER, "minecraft:overworld", List.of(), List.of()),
                new ReceiptStore.Review(Optional.empty())),
            new StoredReceipt.Status.Done(Optional.empty()));

    StoredReceipt rollback =
        store.prepareUnsentRollback(
            applied,
            SERVER,
            new ReceiptStore.RollbackExtras(List.of(), new ReceiptStore.Review(Optional.empty())));
    StoredReceipt done = store.complete(rollback, new StoredReceipt.Status.Done(Optional.empty()));
    store.markRolledBack(applied, done);

    assertEquals(new StoredReceipt.Request.Unsent("minecraft:overworld"), rollback.request());
    assertEquals(new StoredReceipt.Kind.Rollback(applied.id(), List.of()), rollback.kind());
    assertEquals(List.of("receipt.json"), listing(site.resolve("receipts/r-000000000002")));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  // The reader accepts the stores of the receipt fixtures that hold index-only receipts, and
  // refuses the ones that break the schema of an index-only receipt or the rule that a rollback
  // sends a transaction exactly when the receipt it names did.
  @Test
  void readsTheIndexOnlyStoresOfTheReceiptFixtures() throws IOException {
    for (String accepted :
        List.of("applied-index-only", "prepared-index-only", "rolled-back-index-only")) {
      assertInstanceOf(Reading.Accepted.class, readFixture(accepted), accepted);
    }
    assertEquals(
        Cause.INVALID_MEMBERS,
        ((Reading.Refused<List<StoredReceipt>>) readFixture("index-only-with-result"))
            .refusal()
            .cause());
    assertEquals(
        "receipts/r-000000000003: it has no request, and left does not hold every cell of the"
            + " request of r-000000000002",
        ((Reading.Refused<List<StoredReceipt>>) readFixture("index-only-rollback-of-sent"))
            .refusal()
            .reason());
  }

  private Reading<List<StoredReceipt>> readFixture(String name) throws IOException {
    Path from = Path.of(System.getProperty("assembly.fixtureRoot"), "receipt", name, "receipts");
    Path to = site.resolve(name);
    try (Stream<Path> files = Files.walk(from)) {
      for (Path file : files.toList()) {
        Path target = to.resolve("receipts").resolve(from.relativize(file).toString());
        if (Files.isDirectory(file)) {
          Files.createDirectories(target);
        } else {
          Files.copy(file, target);
        }
      }
    }
    return new ReceiptStore(to).read();
  }

  @Test
  void leavesNoTemporaryFileBehindAndTouchesNoOtherReceipt() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt first = store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    byte[] before = Files.readAllBytes(site.resolve("receipts/r-000000000001/receipt.json"));

    store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);

    assertEquals(List.of(), listing(site.resolve(".ae")));
    assertArrayEquals(
        before, Files.readAllBytes(site.resolve("receipts/r-000000000001/receipt.json")));
    assertEquals("r-000000000001", first.id());
  }

  // The JVM cannot set the umask, so each file and the receipt directory are compared
  // with a file and a directory created plainly beside them, which the umask decides.
  @Test
  void theFilesOfAReceiptHaveTheModeOfFilesCreatedPlainlyBesideThem() throws IOException {
    assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    Path directory = site.resolve("receipts/r-000000000001");
    Path plainFile = Files.createFile(directory.resolve("plain"));
    Path plainDirectory = Files.createDirectory(site.resolve("receipts/plain"));
    // Under an owner-only umask a plain file looks like a temporary one and shows nothing.
    assumeFalse(
        Files.getPosixFilePermissions(plainFile)
            .equals(PosixFilePermissions.fromString("rw-------")));
    assertEquals(
        Files.getPosixFilePermissions(plainFile),
        Files.getPosixFilePermissions(directory.resolve("receipt.json")));
    assertEquals(
        Files.getPosixFilePermissions(plainFile),
        Files.getPosixFilePermissions(directory.resolve("request.json")));
    assertEquals(
        Files.getPosixFilePermissions(plainDirectory), Files.getPosixFilePermissions(directory));
  }

  // The temporary names are counted, so once a file is moved its name is free for another writer
  // (a receipt writes two files). A directory sync that fails after the move must leave that name
  // alone. The first receipt's directory cannot be opened for the sync, so every write to it moves
  // its file and then fails, while a second writer keeps taking the same counted names.
  @Test
  void aFailedDirectorySyncDoesNotDiscardAnotherWritersTemporaryFile() throws Exception {
    var store = new ReceiptStore(site);
    StoredReceipt first = store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    StoredReceipt second = store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Path unreadable = site.resolve("receipts/r-000000000001");
    assumeTrue(Files.getFileAttributeView(unreadable, PosixFileAttributeView.class) != null);
    var originalPermissions = Files.getPosixFilePermissions(unreadable);
    Files.setPosixFilePermissions(unreadable, PosixFilePermissions.fromString("-wx------"));
    var otherStore = new ReceiptStore(site);
    var finished = new AtomicBoolean();
    var syncFailures = new AtomicInteger();
    IOException lost = null;
    Runnable failingWriter =
        () -> {
          while (!finished.get()) {
            try {
              otherStore.complete(first, new StoredReceipt.Status.Done(done(first)));
            } catch (EngineIoException _) {
              syncFailures.incrementAndGet();
            }
          }
        };

    var failing = new ArrayList<Thread>();
    try {
      // A user that can open it anyway, such as root, cannot show the failure.
      assumeFalse(Files.isReadable(unreadable));
      Stream.generate(() -> new Thread(failingWriter)).limit(4).forEach(failing::add);
      failing.forEach(Thread::start);
      for (int round = 0; round < 250 && lost == null; round++) {
        try {
          store.complete(second, new StoredReceipt.Status.Done(done(second)));
        } catch (EngineIoException e) {
          lost = e;
        }
      }
    } finally {
      finished.set(true);
      for (Thread thread : failing) {
        if (thread.isAlive()) {
          thread.join();
        }
      }
      Files.setPosixFilePermissions(unreadable, originalPermissions);
    }

    assertNull(lost);
    assertTrue(syncFailures.get() > 0);
  }

  @Test
  void failsWithoutWritingWhenAnotherWriterTookTheIdFirst() throws IOException {
    var store = new ReceiptStore(site);
    store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Path taken = site.resolve("receipts/r-000000000002");

    // The other writer creates the directory between the allocation and this writer's own creation.
    var failure =
        assertThrows(
            EngineIoException.class,
            () ->
                store.prepare(
                    PLAN,
                    SERVER,
                    List.of(),
                    id -> {
                      try {
                        Files.createDirectory(taken);
                      } catch (IOException e) {
                        throw new AssertionError(e);
                      }
                      return request(id);
                    }));

    assertEquals("receipts/r-000000000002", failure.path());
    assertEquals(List.of(), listing(taken));
    // Both files were written before the move failed, and none is left behind.
    assertEquals(List.of(), listing(site.resolve(".ae")));
  }

  // A stop in prepare leaves the store as a reader running beside it sees it at that instant. A
  // receipt directory without both files or any other entry in `receipts/` would make the reader
  // refuse the store, and with it every later apply. The files
  // are written under `.ae` and the directory reaches `receipts/` by one rename, so the reader sees
  // each receipt whole or not at all, however the two threads interleave: a refusal is never a
  // matter of timing. A store that showed a partial receipt shows it to the reader hundreds of
  // times in 30 prepares.
  @Test
  void aReaderBesidePrepareNeverSeesAPartialReceipt() throws Exception {
    var store = new ReceiptStore(site);
    var reader = new ReceiptStore(site);
    var started = new CountDownLatch(1);
    var finished = new AtomicBoolean();
    var polling =
        new FutureTask<Integer>(() -> {
          int reads = 0;
          while (!finished.get()) {
            started.countDown();
            if (reader.read() instanceof Reading.Refused<List<StoredReceipt>> refused) {
              throw new AssertionError(refused.toString());
            }
            reads++;
          }
          return reads;
        });
    Thread thread = new Thread(polling);
    thread.start();

    try {
      started.await();
      for (int i = 0; i < 30; i++) {
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
      }
    } finally {
      finished.set(true);
      thread.join();
    }

    assertTrue(polling.get() > 0);
    var accepted = (Reading.Accepted<List<StoredReceipt>>) store.read();
    assertEquals(30, accepted.value().size());
    assertEquals(List.of(), listing(site.resolve(".ae")));
  }

  @Test
  void movesAPreparedReceiptToDoneAndKeepsItsRequestAndEveryOtherMember() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    byte[] request = Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json"));

    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    assertEquals("done", completed.status().text());
    assertArrayEquals(
        request, Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json")));
    String receipt =
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8);
    assertEquals(
        "{\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + prepared.requestFingerprint()
            + "\",\"result\":{\"cells\":1,\"finished_tick\":1728003,\"id\":\""
            + transactionId(prepared.sentRequest().key())
            + "\",\"key\":\""
            + prepared.sentRequest().key()
            + "\",\"state\":\"done\",\"written\":1},\"rollback_order\":[0],\"server\":\"sandbox\","
            + "\"state\":\"done\"}",
        receipt);
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void movesAPreparedReceiptToFailedWithNoResult() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);

    store.complete(prepared, new StoredReceipt.Status.FailedUnanswered());

    assertEquals(
        "{\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + prepared.requestFingerprint()
            + "\",\"rollback_order\":[0],\"server\":\"sandbox\",\"state\":\"failed\"}",
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8));
    assertInstanceOf(Reading.Accepted.class, store.read());
  }

  @Test
  void keepsTheConfirmChunksOfAnApplyFromPrepareThroughCompletionAndReadsThemBack()
      throws IOException {
    var store = new ReceiptStore(site);
    var chunks =
        List.of(new StoredReceipt.ConfirmChunk(-1, 3), new StoredReceipt.ConfirmChunk(0, -2));
    StoredReceipt prepared = store.prepare(PLAN, SERVER, chunks, ReceiptStoreTestSupport::request);

    store.complete(prepared, new StoredReceipt.Status.FailedUnanswered());

    assertEquals(
        "{\"confirm_chunks\":[[-1,3],[0,-2]],\"kind\":\"apply\",\"plan_id\":\""
            + PLAN
            + "\",\"receipt_id\":\"r-000000000001\",\"request\":\""
            + prepared.requestFingerprint()
            + "\",\"rollback_order\":[0],\"server\":\"sandbox\",\"state\":\"failed\"}",
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8));
    var accepted = (Reading.Accepted<List<StoredReceipt>>) store.read();
    assertEquals(new StoredReceipt.Kind.Apply(chunks), accepted.value().getFirst().kind());
  }

  @Test
  void keepsTheReleaseChunksOfAnApplyThroughEveryRewriteOfItsFileAndReadsThemBack()
      throws IOException {
    var store = new ReceiptStore(site);
    var confirm = List.of(new StoredReceipt.ConfirmChunk(4, 4));
    var released =
        List.of(new StoredReceipt.ConfirmChunk(-1, 3), new StoredReceipt.ConfirmChunk(0, -2));
    StoredReceipt prepared =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                PLAN, SERVER, confirm, released, List.of(), Optional.empty()),
            ReceiptStoreTestSupport::request);
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
    StoredReceipt indexed = store.markIndexed(done, Fingerprint.of(new byte[0]).text());
    StoredReceipt rollback = store.prepareRollback(indexed, SERVER, 1729000, Map.of());
    StoredReceipt doneRollback =
        store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));
    store.markRolledBack(indexed, doneRollback);

    // Written with the receipt, and kept as it was by every rewrite,
    // among them the one that sets the apply `rolled_back`.
    String file =
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8);
    assertTrue(file.contains("\"confirm_chunks\":[[4,4]]"), file);
    assertTrue(file.contains("\"release_chunks\":[[-1,3],[0,-2]]"), file);
    assertTrue(file.contains("\"state\":\"rolled_back\""), file);
    var accepted = (Reading.Accepted<List<StoredReceipt>>) store.read();
    assertEquals(
        new StoredReceipt.Kind.Apply(confirm, OptionalInt.empty(), released),
        accepted.value().getFirst().kind());
    // A rollback receipt has no such member, however its apply receipt is written.
    assertFalse(
        Files.readString(site.resolve("receipts/r-000000000002/receipt.json"))
            .contains("release_chunks"));
  }

  @Test
  void keepsTheSupportsOfAnApplyOutOfTheReceiptAndThroughEveryRewriteOfItsFile()
      throws IOException {
    var store = new ReceiptStore(site);
    var supports = List.of(new Position(0, -1, 0), new Position(-3, 2, 5));
    StoredReceipt prepared =
        store.prepare(
            new ReceiptStore.ApplyInputs(
                PLAN, SERVER, List.of(), List.of(), supports, Optional.empty()),
            ReceiptStoreTestSupport::request);
    StoredReceipt done = store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
    StoredReceipt indexed = store.markIndexed(done, Fingerprint.of(new byte[0]).text());

    // `supports` is the last member of the file, after the receipt's `state`.
    Path receiptFile = site.resolve("receipts/r-000000000001/receipt.json");
    String file = Files.readString(receiptFile, StandardCharsets.UTF_8);
    assertTrue(file.endsWith("\"supports\":[[0,-1,0],[-3,2,5]]}"), file);

    // The rollback leg: setting the apply `rolled_back` changes no member it had,
    // `supports` included.
    StoredReceipt rollback = store.prepareRollback(indexed, SERVER, 1729000, Map.of());
    StoredReceipt doneRollback =
        store.complete(rollback, new StoredReceipt.Status.Done(done(rollback)));
    store.markRolledBack(indexed, doneRollback);

    String undone = Files.readString(receiptFile, StandardCharsets.UTF_8);
    assertTrue(undone.contains("\"state\":\"rolled_back\""), undone);
    assertTrue(undone.endsWith("\"supports\":[[0,-1,0],[-3,2,5]]}"), undone);

    var accepted = (Reading.Accepted<List<StoredReceipt>>) store.read();
    StoredReceipt read = accepted.value().getFirst();
    assertEquals(new StoredReceipt.Kind.Apply(List.of()), read.kind());
    assertTrue(store.hasSupportIn(read, Set.of(new Position(0, -1, 0))));
    assertTrue(store.hasSupportIn(read, Set.of(new Position(-3, 2, 5))));
    assertFalse(store.hasSupportIn(read, Set.of(new Position(0, 0, 0), new Position(-3, 2, 4))));
  }

  @Test
  void refusesToMoveAReceiptThatIsNotPreparedOrToPrepareAgain() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));

    assertThrows(
        EngineFault.class,
        () -> store.complete(completed, new StoredReceipt.Status.FailedUnanswered()));
    assertThrows(
        EngineFault.class, () -> store.complete(prepared, new StoredReceipt.Status.Prepared()));
  }

  @Test
  void givesAReceiptItsIndexOnceAndFaultsOnADifferentFingerprint() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    StoredReceipt completed =
        store.complete(prepared, new StoredReceipt.Status.Done(done(prepared)));
    String after = Fingerprint.of(new byte[0]).text();
    String other = Fingerprint.of(new byte[] {1}).text();

    StoredReceipt indexed = store.markIndexed(completed, after);

    assertEquals(Optional.of(after), indexed.indexAfter());
    assertEquals(indexed, store.markIndexed(indexed, after));
    EngineFault fault = assertThrows(EngineFault.class, () -> store.markIndexed(indexed, other));
    assertEquals("receipt-gains-index-once", fault.invariant());
    String file =
        Files.readString(
            site.resolve("receipts/r-000000000001/receipt.json"), StandardCharsets.UTF_8);
    assertTrue(file.contains("\"index\":{\"after\":\"" + after + "\"}"), file);
  }

  @Test
  void anEmptyOrMissingStoreIsAcceptedAndHoldsNoReceipt() throws IOException {
    assertEquals(new Reading.Accepted<>(List.of()), new ReceiptStore(site).read());

    Files.createDirectories(site.resolve("receipts"));

    assertEquals(new Reading.Accepted<>(List.of()), new ReceiptStore(site).read());
  }

  @Test
  void refusesAStoreWithAFileInItOrAReceiptDirectoryWithAStrayFile() throws IOException {
    var store = new ReceiptStore(site);
    store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Files.writeString(site.resolve("receipts/notes.txt"), "x", StandardCharsets.UTF_8);

    assertEquals("receipts/notes.txt is not a receipt directory", refusal(store).reason());

    Files.delete(site.resolve("receipts/notes.txt"));
    Files.writeString(
        site.resolve("receipts/r-000000000001/notes.txt"), "x", StandardCharsets.UTF_8);

    assertEquals(Cause.WRONG_FILES, refusal(store).cause());
    assertEquals(
        "receipts/r-000000000001 does not hold receipt.json, request.json when it sends one, and"
            + " no other file",
        refusal(store).reason());
  }

  @Test
  void refusesReceiptsThatAreNotNumberedFromOneWithoutAGap() throws IOException {
    var store = new ReceiptStore(site);
    store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Files.move(site.resolve("receipts/r-000000000001"), site.resolve("receipts/r-000000000003"));

    assertEquals(Cause.MISNAMED, refusal(store).cause());
  }

  @Test
  void refusesAReceiptWhoseRequestWasChanged() throws IOException {
    var store = new ReceiptStore(site);
    store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    Path request = site.resolve("receipts/r-000000000001/request.json");
    Files.writeString(
        request,
        Files.readString(request, StandardCharsets.UTF_8).replace("1728600", "1728601"),
        StandardCharsets.UTF_8);

    assertEquals(
        "receipts/r-000000000001: request is not the fingerprint of request.json",
        refusal(store).reason());
  }

  @Test
  void refusesAResultThatNamesAnotherRequestThanTheReceipts() throws IOException {
    var store = new ReceiptStore(site);
    StoredReceipt prepared =
        store.prepare(PLAN, SERVER, List.of(), ReceiptStoreTestSupport::request);
    String print = prepared.requestFingerprint();
    var state =
        new TransactionState(
            prepared.sentRequest().key(),
            new TransactionState.Request.Recorded(print),
            1,
            1,
            new Progress.Done(1728003));
    store.complete(prepared, new StoredReceipt.Status.Done(state));
    assertInstanceOf(Reading.Accepted.class, store.read());

    // Only the result's `request` changes; the receipt's own still names `request.json`.
    String another = "sha256:" + "1d".repeat(32);
    editReceipt(
        site,
        "r-000000000001",
        "\"request\":\"" + print + "\",\"state\"",
        "\"request\":\"" + another + "\",\"state\"");

    assertEquals(
        "receipts/r-000000000001: result.request is not the receipt's request",
        refusal(store).reason());
  }
}
