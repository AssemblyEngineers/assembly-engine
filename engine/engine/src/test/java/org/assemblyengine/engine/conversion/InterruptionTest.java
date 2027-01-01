package org.assemblyengine.engine.conversion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Restart transitions with the original lock released and only durable on-disk evidence.
class InterruptionTest {
  @TempDir Path temp;

  /// A small original tree has an existing lock, empty directory and exact old header bytes.
  private Path create(String name) throws IOException {
    Path root = Files.createDirectory(temp.resolve(name)).toRealPath();
    Files.writeString(
        root.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [1,1,1] } }");
    Files.createDirectories(root.resolve("data/empty"));
    Files.createFile(Files.createDirectories(root.resolve(".ae/index")).resolve("lock"));
    Files.createFile(root.resolve(AcceptLock.FILE));
    return root;
  }

  /// Stop at durable boundaries in both directions and verify the precise decision.
  @Test
  void interruptsAndRestartsBothDirections() throws IOException {
    for (var direction : Journal.Direction.values()) {
      for (var point : Transaction.Point.values()) {
        if (point == Transaction.Point.ROLLBACK_FILE_REMOVED
            || (direction == Journal.Direction.CONVERT && point.name().startsWith("LEDGER_")))
          continue;
        Path root = create(direction.name() + point.name());
        Files.createFile(Files.createDirectories(root.resolve(".ae/jobs")).resolve("serve-1"));
        var proposal = Conversion.prepare(root, "bay");
        var original = proposal.inputs().entries();
        var target = Baseline.entries(proposal.target(), original, proposal.archive());
        if (direction == Journal.Direction.UNDO) {
          Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text());
          Files.createDirectory(root.resolve(".ae-world/jobs"));
          Path cells = Files.createDirectories(root.resolve(".ae-world/scene/cells"));
          byte[] bytes =
              "{\"region\":{\"max\":[0,0,0],\"min\":[0,0,0]},\"runs\":[]}"
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8);
          Files.write(cells.resolve(Fingerprint.of(bytes).digits() + ".json"), bytes);
          target = Undo.prepare(root).before();
        }
        var journal =
            new Journal(
                root,
                direction,
                direction == Journal.Direction.CONVERT ? original : target,
                direction == Journal.Direction.CONVERT ? target : original);
        try (var lock = OperationLock.acquire(root)) {
          var operation =
              new Transaction(
                  journal,
                  event -> {
                    if (event == point) throw new IOException("Interrupted.");
                  });
          assertThrows(
              IOException.class,
              () -> {
                if (direction == Journal.Direction.CONVERT)
                  operation.convert(proposal, lock.lock());
                else operation.undo(proposal.archive().fingerprint().orElseThrow());
              });
        }
        assertThrows(WorldView.Invalid.class, () -> WorldLayout.open(root));
        recoverAndCheckProgress(journal);
        boolean restored =
            journal.phase == Journal.Phase.PREPARE || journal.phase == Journal.Phase.STAGING;
        boolean old = direction == Journal.Direction.CONVERT ? restored : !restored;
        if (old) assertEquals(original, SiteInventory.original(root, "bay").entries());
        else assertEquals(target, SiteInventory.converted(WorldLayout.open(root)).entries());
        assertFalse(Files.exists(root.resolve(Journal.FENCE)));
        assertFalse(Files.exists(root.resolve(Journal.MARKER)));
        assertFalse(Files.exists(journal.sibling));
      }
    }
  }

  /// Recovery counts the original inventory once, even when some entries have already moved.
  private static void recoverAndCheckProgress(Journal journal) throws IOException {
    Path root = journal.root;
    boolean hasJournal =
        Files.exists(journal.sibling.resolve("journal.json"))
            || Files.exists(Completion.path(root).resolve("journal.json"));
    var counts = new java.util.ArrayList<Integer>();
    int inputs = journal.before.size();
    assertEquals(
        new JsonString("recovered"),
        Conversion.recover(
                root,
                (done, total) -> {
                  assertEquals(inputs, total);
                  assertTrue(done > 0 && done <= total);
                  assertTrue(counts.isEmpty() || counts.getLast() < done);
                  counts.add(done);
                })
            .result()
            .members()
            .get("status"));
    if (!hasJournal) {
      assertTrue(counts.isEmpty());
    } else {
      assertEquals(inputs, counts.getLast());
    }
    assertEquals(new JsonString("settled"), Conversion.recover(root).members().get("status"));
  }

  /// A retained lock under a managed name shifts the original header's numbered staging slot.
  @Test
  void recoversUndoWithARetainedAssemblyLock() throws IOException {
    for (var point : java.util.List.of(Transaction.Point.DECIDED, Transaction.Point.RETIRED)) {
      Path root = create(point.name());
      Files.delete(root.resolve("data/empty"));
      Files.delete(root.resolve("data"));
      var proposal = Conversion.prepare(root, "data");
      Conversion.convert(root, "data", Fingerprint.of(proposal.preview()).text());
      Path lock =
          Files.createFile(Files.createDirectories(root.resolve("data/.ae/index")).resolve("lock"));
      var undo = Undo.prepare(root);
      var journal = new Journal(root, Journal.Direction.UNDO, undo.before(), undo.after());
      try (var held = OperationLock.acquire(root)) {
        assertTrue(held.lock().isValid());
        var operation =
            new Transaction(
                journal,
                event -> {
                  if (event == point) throw new IOException("Interrupted.");
                });
        assertThrows(
            IOException.class,
            () -> operation.undo(proposal.archive().fingerprint().orElseThrow()));
      }
      recoverAndCheckProgress(journal);
      assertEquals(0, Files.size(lock));
      assertTrue(Files.exists(root.resolve("site.ae")));
      assertFalse(Files.exists(root.resolve("data/assembly.ae")));
    }
  }

  /// A sealed inventory still counts stationary entries and already removed slots on restart.
  @Test
  void reportsRecoveryAcrossTheCheckpoint() throws IOException {
    for (var point :
        java.util.List.of(
            Transaction.Point.STAGED, Transaction.Point.COMPLETE, Transaction.Point.RETIRED)) {
      checkRecoveryCheckpoint(point);
    }
  }

  /// Stop before publication, after cleanup or during retirement with the same 251 input paths.
  private void checkRecoveryCheckpoint(Transaction.Point point) throws IOException {
    Path root = create(point.name());
    for (int index = 0; index < 244; index++)
      Files.createDirectory(root.resolve("data/item" + index));
    var proposal = Conversion.prepare(root, "bay");
    var original = proposal.inputs().entries();
    assertEquals(251, original.size());
    var target = Baseline.entries(proposal.target(), original, proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, original, target);
    try (var lock = OperationLock.acquire(root)) {
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == point) throw new IOException("Interrupted.");
              });
      assertThrows(IOException.class, () -> operation.convert(proposal, lock.lock()));
    }
    var checkpoints = new java.util.ArrayList<Integer>();
    Conversion.recover(
        root,
        (done, total) -> {
          assertEquals(251, total);
          if (done % 250 == 0 || done == total) checkpoints.add(done);
        });
    assertEquals(java.util.List.of(250, 251), checkpoints, point.name());
  }

  /// Pause a real conversion, preserving the exact disk state for a damaged recovery trial.
  private Journal interrupted(Transaction.Point point) throws IOException {
    Path root = create(point.name());
    var proposal = Conversion.prepare(root, "bay");
    var target =
        Baseline.entries(proposal.target(), proposal.inputs().entries(), proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, proposal.inputs().entries(), target);
    try (var lock = OperationLock.acquire(root)) {
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == point) throw new IOException("Interrupted.");
              });
      assertThrows(IOException.class, () -> operation.convert(proposal, lock.lock()));
    }
    return journal;
  }

  /// A competing accept or its journal must stop recovery before it touches the durable record.
  @Test
  void recoveryWaitsForTheAcceptAndPreservesItsJournal() throws IOException {
    var journal = interrupted(Transaction.Point.PUBLISHED);
    Path root = journal.root;
    Path file = root.resolve(AcceptLock.FILE);
    String identity = LockedInput.identity(file);
    try (var accept = LockedInput.lockAccept(file)) {
      assertTrue(accept.lock.isValid());
      assertEquals(new JsonString("refused"), Conversion.recover(root).members().get("status"));
      assertTrue(Files.isRegularFile(root.resolve(Journal.MARKER)));
    }
    Path pending = Files.createDirectory(root.resolve(AcceptLock.PENDING));
    Path manifest = Files.writeString(pending.resolve("manifest"), "1");
    assertTrue(Conversion.recover(root).toString().contains(AcceptLock.PENDING));
    assertEquals("1", Files.readString(manifest));
    assertTrue(Files.isRegularFile(root.resolve(Journal.MARKER)));
    Files.delete(manifest);
    Files.delete(pending);
    recoverAndCheckProgress(journal);
    assertEquals(identity, LockedInput.identity(file));
  }

  /// Even after the original journal is retired, the completion record protects the lock.
  @Test
  void refusesChangedOrMissingAcceptLockBeforeDiscardingRecoveryEvidence() throws IOException {
    for (var point :
        java.util.List.of(Transaction.Point.PUBLISHED, Transaction.Point.JOURNAL_REMOVED)) {
      var journal = interrupted(point);
      Path root = journal.root;
      Path lock = root.resolve(AcceptLock.FILE);
      Path evidence =
          point == Transaction.Point.PUBLISHED
              ? journal.sibling.resolve("progress.json")
              : Completion.path(root).resolve("complete.json");
      String record = Files.readString(evidence);
      Files.writeString(lock, "modified");
      assertThrows(EngineIoException.class, () -> Conversion.recover(root));
      assertEquals("modified", Files.readString(lock));
      assertEquals(record, Files.readString(evidence));
      Files.delete(lock);
      assertThrows(EngineIoException.class, () -> Conversion.recover(root));
      assertFalse(Files.exists(lock));
      assertEquals(record, Files.readString(evidence));
    }
  }

  /// An old client can create job material even after the original job directory has moved.
  @Test
  void refusesRecoveryWithNewJobMaterialAfterPublication() throws IOException {
    var journal = interrupted(Transaction.Point.PUBLISHED);
    Path jobs = Files.createDirectories(journal.root.resolve(".ae/jobs"));
    Path ledger = Files.writeString(jobs.resolve("serve-1"), "a".repeat(64) + "\n");
    assertThrows(EngineIoException.class, () -> Conversion.recover(journal.root));
    assertEquals("a".repeat(64) + "\n", Files.readString(ledger));
    assertTrue(Files.exists(journal.root.resolve(Journal.MARKER)));
  }

  /// A changed empty directory, missing receipt fence or competing header must stop recovery.
  @Test
  void refusesChangedEvidenceBeforeRecovery() throws IOException {
    var staged = interrupted(Transaction.Point.STAGED);
    Path directory = staged.sibling.resolve("stage/bay/data/empty");
    Files.delete(directory);
    Files.writeString(directory, "foreign");
    assertThrows(EngineIoException.class, () -> Conversion.recover(staged.root));
    assertEquals("foreign", Files.readString(directory, StandardCharsets.UTF_8));
    var moved = interrupted(Transaction.Point.MOVED);
    Files.delete(moved.root.resolve(Journal.FENCE));
    assertThrows(EngineIoException.class, () -> Conversion.recover(moved.root));
    assertTrue(Files.exists(moved.root.resolve(Journal.MARKER)));
    var published = interrupted(Transaction.Point.PUBLISHED);
    Files.writeString(published.root.resolve("site.ae"), "foreign");
    assertThrows(EngineIoException.class, () -> Conversion.recover(published.root));
    assertTrue(Files.isRegularFile(published.root.resolve("world.ae")));
    assertTrue(Files.isRegularFile(published.root.resolve(Journal.FENCE)));
  }

  /// A replacement file at the empty receipt directory must survive a refused recovery.
  @Test
  void preservesReplacementAfterFenceRemoval() throws IOException {
    var journal = interrupted(Transaction.Point.FENCE_REMOVED);
    Path receipts = journal.root.resolve("receipts");
    Files.delete(receipts);
    Files.writeString(receipts, "foreign");
    assertThrows(EngineIoException.class, () -> Conversion.recover(journal.root));
    assertEquals("foreign", Files.readString(receipts));
  }

  /// A second rollback must accept already removed slots after the source has been restored.
  @Test
  void resumesInterruptedRollbackCleanup() throws IOException {
    var journal = interrupted(Transaction.Point.MOVED);
    try (var lock = OperationLock.acquire(journal.root)) {
      assertTrue(lock.lock().isValid());
      var recovery =
          new Transaction(
              Journal.read(journal.root),
              point -> {
                if (point == Transaction.Point.ROLLBACK_FILE_REMOVED)
                  throw new IOException("Interrupted cleanup.");
              });
      assertThrows(IOException.class, recovery::recover);
      assertEquals(Journal.Phase.STAGING, Journal.read(journal.root).phase);
    }
    Conversion.recover(journal.root);
    assertEquals(journal.before, SiteInventory.original(journal.root, "bay").entries());
    assertFalse(Files.exists(journal.sibling));
  }

  /// The restored legacy language must see exactly the original set of design files.
  @Test
  void refusesAdditionalDesignDuringUndoRecovery() throws IOException {
    var journal = interruptedUndo(Transaction.Point.PUBLISHED);
    Path extra = Files.writeString(journal.root.resolve("extra.ae"), "foreign");
    assertThrows(EngineIoException.class, () -> Conversion.recover(journal.root));
    assertEquals("foreign", Files.readString(extra));
    assertTrue(Files.exists(journal.root.resolve(Journal.FENCE)));
  }

  /// In-place modification after staging must still leave the decision at prepare.
  @Test
  void rechecksStationaryLockBeforeUndoDecision() throws IOException {
    var journal = interruptedUndo(Transaction.Point.MOVE_INTENT);
    assertEquals(Journal.Phase.PREPARE, Journal.read(journal.root).phase);
    Conversion.recover(journal.root);
    assertTrue(Files.exists(journal.root.resolve("world.ae")));
    assertEquals("changed", Files.readString(journal.root.resolve(Journal.LOCK)));
  }

  /// Interrupt undo either by modifying a stationary input or stopping after publication.
  private Journal interruptedUndo(Transaction.Point stop) throws IOException {
    Path root = create(stop.name());
    var proposal = Conversion.prepare(root, "bay");
    var original = proposal.inputs().entries();
    var target = Baseline.entries(proposal.target(), original, proposal.archive());
    Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text());
    var journal = new Journal(root, Journal.Direction.UNDO, target, original);
    try (var lock = OperationLock.acquire(root)) {
      assertTrue(lock.lock().isValid());
      var operation =
          new Transaction(
              journal,
              point -> {
                if (point != stop) return;
                if (point == Transaction.Point.MOVE_INTENT) {
                  Files.writeString(root.resolve(Journal.LOCK), "changed");
                } else throw new IOException("Interrupted.");
              });
      assertThrows(
          IOException.class, () -> operation.undo(proposal.archive().fingerprint().orElseThrow()));
    }
    return journal;
  }

  /// Equal-sized replacement bytes on a different inode cannot authorize a commit or completion.
  @Test
  void refusesReplacedLockAtBothBoundaries() throws IOException {
    for (var stop :
        java.util.List.of(Transaction.Point.MOVE_INTENT, Transaction.Point.MARKER_REMOVED)) {
      Path root = create(stop.name());
      Path index = Files.writeString(root.resolve(Journal.LOCK), "old");
      var proposal = Conversion.prepare(root, "bay");
      var original = proposal.inputs().entries();
      var target = Baseline.entries(proposal.target(), original, proposal.archive());
      Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text());
      var journal = new Journal(root, Journal.Direction.UNDO, target, original);
      try (var lock = OperationLock.acquire(root)) {
        assertTrue(lock.lock().isValid());
        var operation =
            new Transaction(
                journal,
                point -> {
                  if (point != stop) return;
                  Files.move(
                      Files.writeString(root.resolve("replacement"), "new"),
                      index,
                      java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                      java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                });
        assertThrows(
            IOException.class,
            () -> operation.undo(proposal.archive().fingerprint().orElseThrow()));
      }
      assertEquals("new", Files.readString(index));
      assertEquals(
          stop == Transaction.Point.MOVE_INTENT ? Journal.Phase.PREPARE : Journal.Phase.COMPLETE,
          journal.phase);
      assertFalse(Files.exists(Completion.path(root)));
      assertThrows(EngineIoException.class, () -> Conversion.recover(root));
    }
  }

  /// An alias through a parent link must never reopen a process-scoped lock in the same JVM.
  @Test
  void keepsLockDuringUndoThroughParentAlias() throws IOException {
    Path root = create("aliased");
    var proposal = Conversion.prepare(root, "bay");
    Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text());
    Path alias = Files.createSymbolicLink(temp.resolve("alias"), root.getParent());
    try (var lock = OperationLock.acquire(root)) {
      assertTrue(lock.lock().isValid());
      var undo = Undo.prepare(alias.resolve(root.getFileName()));
      assertEquals(root, undo.layout().root());
      assertEquals(0, probe(root));
    }
    assertEquals(1, probe(root));
  }

  /// The temporary index lock stays retired while recovery creates its permanent accept lock.
  @Test
  void restoresAbsentLockTreeAfterRecordRemoval() throws IOException {
    checkTemporaryRetirement(Transaction.Point.LOCK_RETIRED);
    checkTemporaryRetirement(Transaction.Point.RECORD_REMOVED);
  }

  /// Resume after either final removal with only the shared accept lock left in the old store.
  private void checkTemporaryRetirement(Transaction.Point stop) throws IOException {
    Path root = create(stop.name());
    Files.delete(root.resolve(Journal.LOCK));
    Files.delete(root.resolve(AcceptLock.FILE));
    Files.delete(root.resolve(".ae/index"));
    Files.delete(root.resolve(".ae"));
    var proposal = Conversion.prepare(root, "bay");
    var target =
        Baseline.entries(proposal.target(), proposal.inputs().entries(), proposal.archive());
    try (var lock = OperationLock.acquire(root)) {
      var journal =
          new Journal(
              root,
              Journal.Direction.CONVERT,
              proposal.inputs().entries(),
              target,
              lock.temporary());
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == stop) throw new IOException("Interrupted.");
              });
      assertThrows(IOException.class, () -> operation.convert(proposal, lock.lock()));
    }
    assertFalse(Files.exists(root.resolve(".ae")));
    if (stop == Transaction.Point.LOCK_RETIRED) {
      for (int attempt = 0; attempt < 2; attempt++) {
        assertEquals(17, runChild(Retirement.class, root));
        assertOnlyAcceptLock(root);
        assertTrue(Files.exists(Completion.path(root)));
      }
    }
    Conversion.recover(root);
    assertOnlyAcceptLock(root);
    assertFalse(Files.exists(Completion.path(root)));
  }

  /// Cleanup leaves one empty lock for a client already waiting on its inode.
  private static void assertOnlyAcceptLock(Path root) throws IOException {
    try (var files = Files.list(root.resolve(".ae"))) {
      assertEquals(java.util.List.of(root.resolve(AcceptLock.FILE)), files.toList());
    }
    assertEquals(0, Files.size(root.resolve(AcceptLock.FILE)));
  }

  /// A preview can outlive its caller. Only the last close makes that path available again.
  @Test
  void excludesAcquisitionUntilEveryPreviewCloses() throws IOException {
    Path root = create("preview");
    Path file = Files.writeString(root.resolve(Journal.LOCK), "ab");
    try (var first = LockedInput.open(file)) {
      try (var second = LockedInput.open(file)) {
        assertEquals('a', second.read());
        assertThrows(IOException.class, () -> OperationLock.acquire(root));
        assertThrows(IOException.class, () -> OperationLock.existing(root));
        try (var other = OperationLock.acquire(create("other"))) {
          assertTrue(other.lock().isValid());
        }
      }
      assertThrows(IOException.class, () -> OperationLock.acquire(root));
      assertEquals('a', first.read());
    }
    try (var held = OperationLock.acquire(root);
        var first = LockedInput.open(file)) {
      assertEquals('a', first.read());
      try (var second = LockedInput.open(file)) {
        assertEquals('a', second.read());
      }
      assertEquals('b', first.read());
      assertEquals(-1, first.read());
      assertTrue(held.lock().isValid());
      assertEquals(0, probe(root));
    }
  }

  /// A nested data path with the same suffix can exceed the maximum size of a Java byte array.
  @Test
  void opensNestedDataWithoutBufferingTheWholeFile() throws IOException {
    Path root = create("nested");
    Path file = root.resolve("data").resolve(Journal.LOCK);
    Files.createDirectories(file.getParent());
    try (var sparse = new RandomAccessFile(file.toFile(), "rw")) {
      sparse.setLength((long) Integer.MAX_VALUE + 1);
    }
    try (var input = LockedInput.open(file);
        var held = OperationLock.acquire(root)) {
      assertEquals(0, input.read());
      assertTrue(held.lock().isValid());
    }
  }

  /// A recovery read of a staged undo file must use the descriptor already holding its lock.
  @Test
  void keepsStagedLedgerLockedAfterRecoveryValidation() throws IOException {
    var journal = interruptedUndo("staged");
    var move =
        journal.publication.stream()
            .filter(candidate -> LedgerRestore.ledger(candidate.entry()))
            .findFirst()
            .orElseThrow();
    Path slot = temp.resolve(move.source());
    var ledgers = LedgerLocks.recover(journal);
    try (ledgers;
        var lock = OperationLock.acquire(journal.root)) {
      assertTrue(lock.lock().isValid());
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.MOVE_INTENT) {
                  assertEquals(0, runChild(Probe.class, slot));
                  throw new IOException("Interrupted after validation.");
                }
              });
      assertThrows(IOException.class, operation::recover);
    }
    recoverAndCheckProgress(journal);
  }

  /// A registration made after publishing the jobs directory conflicts before ledger intent.
  @Test
  void reportsLedgerConflictBeforeIntentAndOnRecovery() throws IOException {
    var journal = interruptedUndo("occupied");
    Path ledger = journal.root.resolve(".ae/jobs/serve-1");
    var ledgers = LedgerLocks.recover(journal);
    try (ledgers;
        var lock = OperationLock.acquire(journal.root)) {
      assertTrue(lock.lock().isValid());
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.MOVED
                    && journal.current().entry().path().equals(".ae/jobs"))
                  Files.writeString(ledger, "new registration");
              });
      var conflict = assertThrows(WorldView.Invalid.class, operation::recover);
      assertEquals(".ae/jobs/serve-1", conflict.path());
      assertTrue(conflict.getMessage().contains("Close ae serve"));
    }
    var refusal = Conversion.recover(journal.root).toString();
    assertTrue(refusal.contains("Close ae serve"));
    assertTrue(refusal.contains(".ae/jobs/serve-1"));
    assertEquals("new registration", Files.readString(ledger));
    Files.delete(ledger);
    recoverAndCheckProgress(journal);
  }

  /// Stop an undo after its commit decision, with the archived ledger still in its numbered slot.
  private Journal interruptedUndo(String name) throws IOException {
    Path root = create(name);
    Files.createFile(Files.createDirectories(root.resolve(".ae/jobs")).resolve("serve-1"));
    var proposal = Conversion.prepare(root, "bay");
    Conversion.convert(root, "bay", Fingerprint.of(proposal.preview()).text());
    var undo = Undo.prepare(root);
    var journal = new Journal(root, Journal.Direction.UNDO, undo.before(), undo.after());
    try (var lock = OperationLock.acquire(root)) {
      assertTrue(lock.lock().isValid());
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.DECIDED) throw new IOException("Interrupted undo.");
              });
      assertThrows(
          IOException.class, () -> operation.undo(proposal.archive().fingerprint().orElseThrow()));
    }
    return Journal.read(root);
  }

  /// Reverse a quarantined ledger and interrupt recovery at each step of its restoration.
  @Test
  void resumesLedgerRestorationAfterEveryLinkBoundary() throws IOException {
    for (var point :
        java.util.List.of(
            Transaction.Point.LEDGER_LINKED,
            Transaction.Point.LEDGER_LINK_SYNCED,
            Transaction.Point.LEDGER_UNLINKED)) {
      var journal = interruptedLedger(point.name());
      var ledgers = LedgerLocks.recover(journal);
      try (ledgers;
          var lock = OperationLock.acquire(journal.root)) {
        assertTrue(lock.lock().isValid());
        var recovery =
            new Transaction(
                journal,
                event -> {
                  if (event == point) throw new IOException("Interrupted restoration.");
                });
        assertThrows(IOException.class, recovery::recover);
      }
      recoverAndCheckProgress(journal);
      assertEquals(journal.before, SiteInventory.original(journal.root, "bay").entries());
    }
  }

  /// A new registration at the restoration boundary must survive even when the old file is empty.
  @Test
  void refusesCompetingRegistrationWithoutReplacingEitherFile() throws IOException {
    var journal = interruptedLedger("conflict");
    var move = journal.current();
    Path slot = temp.resolve(move.destination());
    Path ledger = Files.writeString(temp.resolve(move.source()), "a".repeat(64) + "\n");
    assertThrows(WorldView.Invalid.class, () -> LedgerRestore.link(slot, ledger, move.entry()));
    assertTrue(Conversion.recover(journal.root).toString().contains("Close ae serve"));
    assertEquals("a".repeat(64) + "\n", Files.readString(ledger));
    assertEquals(0, Files.size(slot));
    Files.delete(ledger);
    recoverAndCheckProgress(journal);
  }

  /// Stop after the ledger has moved to its slot while its original directory is still present.
  private Journal interruptedLedger(String name) throws IOException {
    Path root = create(name);
    Files.createFile(Files.createDirectories(root.resolve(".ae/jobs")).resolve("serve-1"));
    var proposal = Conversion.prepare(root, "bay");
    var original = proposal.inputs().entries();
    var target = Baseline.entries(proposal.target(), original, proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, original, target);
    try (var lock = OperationLock.acquire(root);
        var ledgers = LedgerLocks.acquire(root)) {
      ledgers.check(root, original);
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.MOVED
                    && LedgerRestore.ledger(journal.current().entry()))
                  throw new IOException("Interrupted quarantine.");
              });
      assertThrows(IOException.class, () -> operation.convert(proposal, lock.lock()));
    }
    return Journal.read(root);
  }

  /// A recovery descriptor registered under a slot stays exclusive after the original name returns.
  @Test
  void competingPreviewCannotUnlockAReversedLedger() throws IOException {
    Path root = create("reversed");
    Path ledger = Files.createDirectories(root.resolve(".ae/jobs")).resolve("serve-1");
    Path slot = Files.createFile(temp.resolve("old-1"));
    try (var held = LockedInput.lockLedger(slot)) {
      Files.move(slot, ledger);
      assertTrue(Conversion.preview(root, "bay").toString().contains("Close ae serve"));
      assertTrue(held.lock.isValid());
      assertEquals(0, runChild(Probe.class, ledger));
    }
  }

  /// A competing process must still see both ledgers locked after hashing and quarantine.
  @Test
  void holdsEveryLedgerUntilPublication() throws IOException {
    Path root = create("ledgers");
    Path jobs = Files.createDirectories(root.resolve(".ae/jobs"));
    Files.createFile(jobs.resolve("serve-1"));
    Files.createFile(jobs.resolve("serve-2"));
    var proposal = Conversion.prepare(root, "bay");
    var target =
        Baseline.entries(proposal.target(), proposal.inputs().entries(), proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, proposal.inputs().entries(), target);
    var slots =
        journal.quarantine.stream()
            .filter(move -> move.entry().path().startsWith(".ae/jobs/serve-"))
            .map(move -> temp.resolve(move.destination()))
            .toList();
    assertEquals(2, slots.size());
    try (var ledgers = LedgerLocks.acquire(root);
        var lock = OperationLock.acquire(root)) {
      ledgers.check(root, proposal.inputs().entries());
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.STAGED) {
                  assertEquals(0, runChild(Probe.class, jobs.resolve("serve-1")));
                  assertEquals(0, runChild(Probe.class, jobs.resolve("serve-2")));
                }
                if (event == Transaction.Point.PUBLISHED) {
                  for (Path slot : slots) assertEquals(0, runChild(Probe.class, slot));
                }
              });
      operation.convert(proposal, lock.lock());
    }
  }

  /// A second process must see the original inode locked even after archive reads and cleanup.
  @Test
  void keepsTheOriginalLockAcrossAllReads() throws IOException {
    Path root = create("locked");
    var proposal = Conversion.prepare(root, "bay");
    var target =
        Baseline.entries(proposal.target(), proposal.inputs().entries(), proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, proposal.inputs().entries(), target);
    try (var lock = OperationLock.acquire(root)) {
      SiteInventory.original(root, "bay");
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.STAGED || event == Transaction.Point.COMPLETE) {
                  assertEquals(0, probe(root));
                }
              });
      operation.convert(proposal, lock.lock());
    }
    assertEquals(1, probe(root));
  }

  /// Run in a fresh process since a same-process overlapping lock can mask a released kernel lock.
  private static int probe(Path root) throws IOException {
    return runChild(Probe.class, root.resolve(Journal.LOCK));
  }

  /// Use an independent process so neither held descriptors nor cleanup hooks survive a stop.
  static int runChild(Class<?> entry, Path argument) throws IOException {
    var child = startChild(entry, argument);
    try {
      return child.waitFor();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException(interrupted);
    }
  }

  /// A waiting writer must open its descriptor before the layout changes.
  static Process startChild(Class<?> entry, Path argument) throws IOException {
    return new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            System.getProperty("java.class.path"),
            entry.getName(),
            argument.toString())
        .start();
  }

  /// Stop without running cleanup immediately after the retirement boundary on each restart.
  public static final class Retirement {
    /// Probe the shared exclusion after index retirement and before removing the completion record.
    public static void main(String[] args) throws IOException {
      Path root = Path.of(args[0]);
      Completion.recover(
          root,
          point -> {
            if (point == Transaction.Point.LOCK_RETIRED) {
              int exit = runChild(Probe.class, root.resolve(AcceptLock.FILE));
              Runtime.getRuntime().halt(exit == 0 ? 17 : 1);
            }
          });
    }
  }

  /// Exit with zero only if another process still holds the original lock.
  public static final class Probe {
    /// Try the existing lock without creating a new inode.
    public static void main(String[] args) throws IOException {
      try (var file =
              java.nio.channels.FileChannel.open(
                  Path.of(args[0]), java.nio.file.StandardOpenOption.WRITE);
          var lock = file.tryLock()) {
        if (lock != null) System.exit(1);
      }
    }
  }

  /// A corrupt journal cannot authorize automatic removal of a fence or a retained input.
  @Test
  void refusesAnAmbiguousDecision() throws IOException {
    Path root = create("unsafe");
    var proposal = Conversion.prepare(root, "bay");
    var target =
        Baseline.entries(proposal.target(), proposal.inputs().entries(), proposal.archive());
    var journal = new Journal(root, Journal.Direction.CONVERT, proposal.inputs().entries(), target);
    try (var lock = OperationLock.acquire(root)) {
      var operation =
          new Transaction(
              journal,
              event -> {
                if (event == Transaction.Point.FENCED) throw new IOException("Interrupted.");
              });
      assertThrows(IOException.class, () -> operation.convert(proposal, lock.lock()));
    }
    Path record = journal.sibling.resolve("progress.json");
    String bytes = Files.readString(record, StandardCharsets.UTF_8);
    Files.writeString(record, bytes.replace("\"decision\":\"prepare\"", "\"decision\":\"commit\""));
    assertThrows(EngineIoException.class, () -> Conversion.recover(root));
    assertTrue(Files.isRegularFile(root.resolve(Journal.FENCE)));
    assertTrue(Files.isRegularFile(root.resolve("site.ae")));
    Files.writeString(record, bytes);
    Conversion.recover(root);
    assertEquals(proposal.inputs().entries(), SiteInventory.original(root, "bay").entries());
  }
}
