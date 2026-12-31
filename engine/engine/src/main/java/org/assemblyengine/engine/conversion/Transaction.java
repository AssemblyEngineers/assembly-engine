package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.conversion.authority.ConversionPermit;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.store.FileDurability;

/// The durable decision separates reversible quarantine from forward-only publication.
final class Transaction {
  private final FileDurability disk;
  private final Journal journal;
  private final Path root;
  private final Path sibling;
  private final Path stage;

  private final Path parent;
  private final Boundary boundary;
  private final Progress progress;
  private int checkedInputs;

  /// Durable points at which an interruption can be reproduced without a live process.
  enum Point {
    PAGE_SYNCED,
    MARKER_SYNCED,
    STAGED,
    ROLLBACK_FILE_REMOVED,
    RECEIPTS_FENCED,
    FENCED,
    MOVE_INTENT,
    LEDGER_LINKED,
    LEDGER_LINK_SYNCED,
    LEDGER_UNLINKED,
    MOVED,
    DECIDED,
    PUBLISHED,
    DELETE_INTENT,
    DELETED,
    COMPLETE,
    FENCE_REMOVED,
    MARKER_REMOVED,
    RETIRED,
    PROGRESS_REMOVED,
    JOURNAL_REMOVED,
    LOCK_RETIRED,
    RECORD_REMOVED
  }

  /// A test can interrupt after a specific durable operation.
  @FunctionalInterface
  interface Boundary {
    /// Observe the point after the corresponding filesystem action.
    void reached(Point point) throws IOException;
  }

  /// Both normal execution and an interrupted test use the same on-disk state transitions.
  Transaction(Journal journal, Boundary boundary) {
    this(journal, boundary, (_, _) -> {});
  }

  /// Anchor all relative paths in the checked parent. Progress observes but never directs moves.
  Transaction(Journal journal, Boundary boundary, Progress progress) {
    this.progress = progress;
    this.boundary = boundary;
    this.journal = journal;
    this.disk = journal.disk;
    journal.observe(boundary);
    root = journal.root;
    parent = java.util.Objects.requireNonNull(root.getParent());
    sibling = journal.sibling;
    stage = sibling.resolve("stage");
  }

  /// Stage a fenced private projection, check it, then close off ordinary writers.
  void convert(Conversion.Proposal proposal, FileLock lock) throws IOException {
    Fingerprint seal = start();
    for (String folder : proposal.target().directories())
      Files.createDirectory(stage.resolve(folder));
    for (ArchiveEntry input : proposal.inputs().entries()) {
      String target = proposal.target().moves().get(input.path());
      if (target != null && input.fingerprint().isPresent()) {
        Path copy = stage.resolve(target);
        Files.copy(root.resolve(input.path()), copy);
        disk.force(copy);
      }
    }
    for (var file : proposal.target().generated().entrySet()) {
      disk.write(
          stage.resolve(file.getKey()),
          file.getValue(),
          StandardOpenOption.CREATE_NEW,
          StandardOpenOption.WRITE);
    }
    Path pack = stage.resolve(UndoArchive.ARCHIVE);
    try (var out = Files.newOutputStream(pack, StandardOpenOption.CREATE_NEW)) {
      UndoArchive.write(root, journal.before, out);
    }
    disk.force(pack);
    var layout =
        WorldLayout.checked(OpenedWorld.openStaged(new ConversionPermit(sibling, lock, seal)));
    verify(stage, journal.after);
    boolean compared = false;
    try {
      Comparisons.check(proposal, layout);
      compared = true;
    } finally {
      if (!compared) finishRollback();
    }
    finishPreparation();
  }

  /// Undo stages only numbered bytes from the checked archive, never an old runnable directory.
  void undo(Fingerprint expected) throws IOException {
    start();
    // Retained paths can shift positions, so use the sealed target order for slot numbers.
    var slots = new java.util.LinkedHashMap<ArchiveEntry, Path>();
    for (int index = 0; index < journal.after.size(); index++) {
      var entry = journal.after.get(index);
      if (entry.fingerprint().isPresent()) slots.put(entry, stage.resolve(journal.slot(index)));
    }
    UndoArchive.restore(root.resolve(UndoArchive.ARCHIVE), expected, slots, disk);
    finishPreparation();
  }

  /// The first journal applies only to private scratch. No exposed inputs move in this phase.
  private Fingerprint start() throws IOException {
    Files.createDirectory(sibling);
    disk.force(parent);
    Fingerprint seal = journal.save();
    Files.createDirectory(stage);
    writeMarker(stage.resolve(Journal.MARKER));
    return seal;
  }

  /// Verify both before and after inventories before fencing and making any move.
  private void finishPreparation() throws IOException {
    checkOriginalLock();
    for (int index = 0; index < journal.after.size(); index++) {
      var entry = journal.after.get(index);
      if (entry.fingerprint().isEmpty()) Files.createDirectory(stage.resolve(journal.slot(index)));
    }
    for (var move : journal.publication) check(move.source(), move.entry());
    syncDirectories(stage);
    verify(root, journal.before);
    reportStationary();
    boundary.reached(Point.STAGED);
    journal.advance(Journal.Phase.PREPARE);
    Path receipts = root.resolve("receipts");
    if (Files.notExists(receipts, LinkOption.NOFOLLOW_LINKS)) {
      Files.createDirectory(receipts);
      disk.force(root);
    }
    publishMarker(Journal.FENCE);
    boundary.reached(Point.RECEIPTS_FENCED);
    publishMarker(Journal.MARKER);
    boundary.reached(Point.FENCED);
    moveForward();
    checkOriginalLock();
    journal.advance(Journal.Phase.COMMIT);
    boundary.reached(Point.DECIDED);
    finishCommit();
  }

  /// The stationary locks never move. Their bytes must still match at the decision boundary.
  private void checkOriginalLock() throws IOException {
    OperationLock.requireIdentity(root);
    AcceptLock.checkOriginal(root, journal.originalAccept());
    var original = journal.direction == Journal.Direction.UNDO ? journal.after : journal.before;
    for (var entry : original) {
      if (entry.path().equals(Journal.LOCK)
          && !entry.equals(ArchiveEntry.inspect(root, entry.path()))) {
        throw new IOException("Changed original lock: " + entry.path());
      }
    }
  }

  /// Restart using the durable decision, never the presence of a particular header.
  void recover() throws IOException {
    AcceptLock.checkOriginal(root, journal.originalAccept());
    if (journal.phase == Journal.Phase.PREPARE && (journal.intent || journal.cursor > 0))
      requireFence();
    if (journal.phase == Journal.Phase.COMMIT || journal.phase == Journal.Phase.CLEANUP)
      requireFence();
    if (journal.phase == Journal.Phase.CLEANUP || journal.phase == Journal.Phase.COMPLETE) {
      verify(root, journal.after);
    }
    if (journal.phase == Journal.Phase.STAGING || journal.phase == Journal.Phase.PREPARE)
      checkStage();
    validateRecovery();
    if (journal.phase != Journal.Phase.STAGING) reportStationary();
    journal.discardUnpublished();
    Path next = sibling.resolve("marker.next");
    if (Files.exists(next, LinkOption.NOFOLLOW_LINKS)) {
      if (journal.phase != Journal.Phase.PREPARE || journal.cursor != 0) {
        throw new IOException("Unexpected pending marker.");
      }
      removeMarker(next);
    }
    switch (journal.phase) {
      case STAGING -> finishRollback();
      case PREPARE -> {
        reversePreparation();
        finishRollback();
      }
      case COMMIT, CLEANUP -> finishCommit();
      case COMPLETE -> finishRemovals();
    }
  }

  /// Check every completed and pending move before touching a potentially ambiguous root.
  private void validateRecovery() throws IOException {
    switch (journal.phase) {
      case STAGING -> {
        verify(root, journal.before, this::report);
        for (var move : journal.quarantine) requireAbsent(move.destination());
      }
      case PREPARE -> {
        checkSequence(journal.quarantine);
        for (var move : journal.publication) check(move.source(), move.entry());
      }
      case COMMIT -> {
        for (var move : journal.quarantine) {
          check(move.destination(), move.entry());
          report();
        }
        checkSequence(journal.publication);
      }
      case CLEANUP -> checkDeletionProgress();
      case COMPLETE -> {
        for (var move : journal.cleanup) {
          requireAbsent(move.destination());
          report();
        }
      }
    }
  }

  /// An intent may have reached either side. Every other move must match the durable cursor.
  private void checkSequence(List<Journal.Move> moves) throws IOException {
    for (int index = 0; index < moves.size(); index++) {
      var move = moves.get(index);
      if (LedgerRestore.pendingPair(journal, move)) {
        LedgerRestore.checkPair(
            parent.resolve(move.source()), parent.resolve(move.destination()), move.entry());
        if (journal.phase == Journal.Phase.PREPARE) report();
        continue;
      }
      boolean completed = index < journal.cursor;
      if (index == journal.cursor && journal.intent) {
        completed = Files.exists(parent.resolve(move.destination()), LinkOption.NOFOLLOW_LINKS);
      }
      String present = completed ? move.destination() : move.source();
      String absent = completed ? move.source() : move.destination();
      if (LedgerRestore.ledger(move.entry())
          && !Files.notExists(parent.resolve(absent), LinkOption.NOFOLLOW_LINKS)) {
        throw LedgerRestore.conflict(move.entry());
      }
      requireAbsent(absent);
      var actual = ArchiveEntry.inspect(parent, present);
      if (!actual.fingerprint().equals(move.entry().fingerprint())
          || actual.size() != move.entry().size()) {
        throw new IOException("Changed recovery evidence: " + present);
      }
      if (journal.phase == Journal.Phase.PREPARE) report();
    }
  }

  /// Deletion may be absent only behind the cursor or at an announced deletion.
  private void checkDeletionProgress() throws IOException {
    for (int index = 0; index < journal.cleanup.size(); index++) {
      var move = journal.cleanup.get(index);
      String path = move.destination();
      if (index < journal.cursor) {
        requireAbsent(path);
      } else if (index != journal.cursor
          || !journal.intent
          || !Files.notExists(parent.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
        check(path, move.entry());
      }
      report();
    }
  }

  /// Stationary inputs have no quarantine slot. Count them after inventory or recovery checks.
  private void reportStationary() {
    int stationary = journal.before.size() - journal.quarantine.size();
    for (int index = 0; index < stationary; index++) report();
  }

  /// Reserve the final count for successful completion, even when all inputs have been checked.
  private void report() {
    int total = journal.before.size();
    if (++checkedInputs < total) progress.reached(checkedInputs, total);
  }

  private void requireAbsent(String path) throws IOException {
    if (!Files.notExists(parent.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Unexpected recovery evidence: " + path);
    }
  }

  /// A recorded intent may be observed on either side, but only on one side.
  private void moveForward() throws IOException {
    while (journal.cursor < journal.sequence().size()) {
      var move = journal.current();
      if (!journal.intent) {
        check(move.source(), move.entry());
        if (!Files.notExists(parent.resolve(move.destination()), LinkOption.NOFOLLOW_LINKS)) {
          if (LedgerRestore.ledger(move.entry())) throw LedgerRestore.conflict(move.entry());
          throw new IOException("Occupied conversion destination: " + move.destination());
        }
        journal.intent = true;
        journal.save();
        boundary.reached(Point.MOVE_INTENT);
      }
      move(move.source(), move.destination(), move.entry());
      boundary.reached(Point.MOVED);
      journal.intent = false;
      journal.cursor++;
      journal.save();
      if (journal.phase == Journal.Phase.PREPARE) report();
    }
  }

  /// Reverse the current intent first, then each completed move with a synced reverse intent.
  private void reversePreparation() throws IOException {
    while (journal.intent || journal.cursor > 0) {
      if (!journal.intent) {
        journal.cursor--;
        check(journal.current().destination(), journal.current().entry());
        journal.intent = true;
        journal.save();
      }
      var move = journal.current();
      move(move.destination(), move.source(), move.entry());
      journal.intent = false;
      journal.save();
    }
  }

  /// Only a single expected file or an empty directory may cross the atomic rename boundary.
  private void move(String from, String to, ArchiveEntry expected) throws IOException {
    Path source = parent.resolve(from);
    Path destination = parent.resolve(to);
    boolean present = Files.exists(source, LinkOption.NOFOLLOW_LINKS);
    boolean restoring =
        LedgerRestore.ledger(expected) && destination.equals(root.resolve(expected.path()));
    boolean paired = restoring && LedgerRestore.pendingPair(journal, journal.current());
    if (!paired && present == Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Ambiguous move: " + from);
    }
    if (present) {
      if (!paired) check(from, expected);
      Path folder = java.util.Objects.requireNonNull(destination.getParent());
      String relative = org.assemblyengine.engine.language.SiteDirectory.relative(parent, folder);
      if (ArchiveEntry.inspect(parent, relative).fingerprint().isPresent()) {
        throw new IOException("Unsafe destination parent: " + to);
      }
      if (restoring) restoreLedger(source, destination, expected);
      else Files.move(source, destination, StandardCopyOption.ATOMIC_MOVE);
    }
    disk.syncParent(source);
    disk.syncParent(destination);
    check(to, expected);
  }

  /// Publish without replacing a concurrent registration. Keep both names until the new one is
  /// durable, so a restart can safely resume the recorded intent.
  private void restoreLedger(Path source, Path destination, ArchiveEntry expected)
      throws IOException {
    if (!LedgerRestore.pendingPair(journal, journal.current())) {
      LedgerRestore.link(source, destination, expected);
      boundary.reached(Point.LEDGER_LINKED);
    }
    disk.syncParent(destination);
    boundary.reached(Point.LEDGER_LINK_SYNCED);
    LedgerRestore.checkPair(source, destination, expected);
    Files.delete(source);
    boundary.reached(Point.LEDGER_UNLINKED);
  }

  /// A slot's physical name differs from the logical name in the checked inventory.
  private void check(String path, ArchiveEntry expected) throws IOException {
    var actual = ArchiveEntry.inspect(parent, path);
    if (!actual.fingerprint().equals(expected.fingerprint()) || actual.size() != expected.size()) {
      throw new IOException("Changed transaction evidence: " + path);
    }
    if (actual.fingerprint().isEmpty()) {
      try (var contents = Files.list(parent.resolve(path))) {
        if (contents.findAny().isPresent()) throw new IOException("Nonempty directory: " + path);
      }
    }
  }

  /// Complete publication, then retire only the verified original slots.
  private void finishCommit() throws IOException {
    requireFence();
    if (journal.phase == Journal.Phase.COMMIT) {
      moveForward();
      verify(root, journal.after);
      for (var move : journal.quarantine) check(move.destination(), move.entry());
      journal.advance(Journal.Phase.CLEANUP);
      boundary.reached(Point.PUBLISHED);
    }
    AcceptLock.checkOriginal(root, journal.originalAccept());
    verify(root, journal.after);
    while (journal.cursor < journal.cleanup.size()) {
      var move = journal.current();
      Path file = parent.resolve(move.destination());
      if (!journal.intent) {
        check(move.destination(), move.entry());
        journal.intent = true;
        journal.save();
        boundary.reached(Point.DELETE_INTENT);
      }
      if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
        check(move.destination(), move.entry());
        Files.delete(file);
      }
      disk.force(sibling);
      boundary.reached(Point.DELETED);
      journal.cursor++;
      journal.intent = false;
      journal.save();
    }
    removeStage();
    journal.advance(Journal.Phase.COMPLETE);
    boundary.reached(Point.COMPLETE);
    finishRemovals();
  }

  /// No authoritative input is discarded while reversing a prepare decision.
  private void finishRollback() throws IOException {
    verify(root, journal.before);
    if (journal.phase == Journal.Phase.PREPARE) {
      removeMarker(root.resolve(Journal.FENCE));
      removeEmptyReceipts(journal.before);
      removeMarker(root.resolve(Journal.MARKER));
      // The source is intact again. Persist the scratch-only phase before deleting any slot.
      journal.advance(Journal.Phase.STAGING);
    }
    removeStage();
    Completion.finish(journal, journal.before, boundary);
  }

  /// A successful world may be opened only when the journal and marker have both gone.
  private void finishRemovals() throws IOException {
    AcceptLock.checkOriginal(root, journal.originalAccept());
    verify(root, journal.after);
    removeMarker(root.resolve(Journal.FENCE));
    boundary.reached(Point.FENCE_REMOVED);
    removeEmptyReceipts(journal.after);
    removeMarker(root.resolve(Journal.MARKER));
    boundary.reached(Point.MARKER_REMOVED);
    Completion.finish(journal, journal.after, boundary);
  }

  /// Retain the original receipts directory even when it contains no entries.
  private void removeEmptyReceipts(List<ArchiveEntry> entries) throws IOException {
    Path receipts = root.resolve("receipts");
    if (entries.stream().anyMatch(entry -> entry.path().equals("receipts"))
        || Files.notExists(receipts, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isDirectory(receipts, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Changed receipts directory.");
    }
    try (var children = Files.list(receipts)) {
      if (children.findAny().isPresent()) throw new IOException("Nonempty receipts directory.");
    }
    Files.delete(receipts);
    disk.force(root);
  }

  /// The private stage has only the expected projection, numbered slots and its marker.
  private void removeStage() throws IOException {
    if (Files.notExists(stage, LinkOption.NOFOLLOW_LINKS)) return;
    for (int index = journal.after.size() - 1; index >= 0; index--) {
      var entry = journal.after.get(index);
      Path slot = stage.resolve(journal.slot(index));
      if (Files.exists(slot, LinkOption.NOFOLLOW_LINKS)) {
        check(org.assemblyengine.engine.language.SiteDirectory.relative(parent, slot), entry);
        Files.delete(slot);
        disk.syncParent(slot);
        if (journal.phase == Journal.Phase.STAGING && entry.fingerprint().isPresent()) {
          boundary.reached(Point.ROLLBACK_FILE_REMOVED);
        }
      }
    }
    if (journal.direction == Journal.Direction.CONVERT) {
      for (var entry : journal.after.reversed()) {
        if (entry.fingerprint().isEmpty()) {
          Path directory = stage.resolve(entry.path());
          if (Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
            check(
                org.assemblyengine.engine.language.SiteDirectory.relative(parent, directory),
                entry);
            Files.delete(directory);
            disk.syncParent(directory);
          }
        }
      }
    }
    removeMarker(stage.resolve(Journal.MARKER));
    Files.delete(stage);
    disk.force(sibling);
  }

  /// A replacement directory or a foreign file must be refused before deleting any scratch.
  private void checkStage() throws IOException {
    if (Files.notExists(stage, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isDirectory(stage, LinkOption.NOFOLLOW_LINKS)
        || !Files.isDirectory(sibling, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Unsafe conversion staging directory.");
    }
    var expected = new java.util.TreeMap<String, ArchiveEntry>();
    for (int i = 0; i < journal.after.size(); i++) {
      var entry = journal.after.get(i);
      expected.put(journal.slot(i), entry);
      if (journal.direction == Journal.Direction.CONVERT) expected.put(entry.path(), entry);
    }
    try (var paths = Files.walk(stage)) {
      for (Path path : paths.toList()) {
        if (path.equals(stage)) continue;
        if (path.equals(stage.resolve(Journal.MARKER))) {
          checkMarker(path);
          continue;
        }
        String name = org.assemblyengine.engine.language.SiteDirectory.relative(stage, path);
        var entry = expected.get(name);
        if (entry == null) throw new IOException("Unexpected staged evidence: " + name);
        var observed = ArchiveEntry.inspect(stage, name);
        if (!observed.fingerprint().equals(entry.fingerprint())
            || observed.size() != entry.size()) {
          throw new IOException("Changed staged evidence: " + name);
        }
      }
    }
  }

  /// Publish a fully synced marker atomically. No old client can see an empty placeholder.
  private void publishMarker(String path) throws IOException {
    Path temporary = sibling.resolve("marker.next");
    writeMarker(temporary);
    boundary.reached(Point.MARKER_SYNCED);
    Path marker = root.resolve(path);
    if (!Files.notExists(marker, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Existing fence: " + path);
    Files.move(temporary, marker, StandardCopyOption.ATOMIC_MOVE);
    disk.syncParent(marker);
    disk.force(sibling);
  }

  private void writeMarker(Path marker) throws IOException {
    disk.write(marker, markerBytes(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    disk.syncParent(marker);
  }

  private byte[] markerBytes() {
    return sibling.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
  }

  /// Check both fences as long as the original or target may be incomplete.
  private void requireFence() throws IOException {
    checkMarker(root.resolve(Journal.FENCE));
    checkMarker(root.resolve(Journal.MARKER));
  }

  /// A stale or foreign fence cannot authorize a move or deletion.
  private void checkMarker(Path marker) throws IOException {
    if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
        || !java.util.Arrays.equals(markerBytes(), Files.readAllBytes(marker))) {
      throw new IOException("Changed conversion fence: " + marker.getFileName());
    }
  }

  /// An already removed marker is only expected during final cleanup.
  private void removeMarker(Path marker) throws IOException {
    if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) return;
    checkMarker(marker);
    Files.delete(marker);
    disk.syncParent(marker);
  }

  /// Ensure all files and directories match the independently derived inventory.
  static void verify(Path location, List<ArchiveEntry> expected) throws IOException {
    verify(location, expected, () -> {});
  }

  /// Staging recovery checks the intact source entry by entry before discarding private files.
  private static void verify(Path location, List<ArchiveEntry> expected, Runnable checked)
      throws IOException {
    boolean original = expected.stream().anyMatch(e -> e.path().equals("site.ae"));
    String competing = original ? "world.ae" : "site.ae";
    if (!Files.notExists(location.resolve(competing), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Competing header: " + competing);
    }
    for (var entry : expected) {
      if (!entry.equals(ArchiveEntry.inspect(location, entry.path()))) {
        throw new IOException("Changed conversion input: " + entry.path());
      }
      checked.run();
    }
    verifyManaged(location, expected);
  }

  /// Ignore unrelated files outside the managed trees, but never accept a new managed input.
  private static void verifyManaged(Path location, List<ArchiveEntry> expected) throws IOException {
    var known = new java.util.LinkedHashSet<String>();
    var roots = new java.util.LinkedHashSet<String>();
    boolean original = expected.stream().anyMatch(e -> e.path().equals("site.ae"));
    for (var entry : expected) {
      known.add(entry.path());
      if (!entry.path().contains("/") && entry.fingerprint().isEmpty()) {
        if (original && SiteInventory.designDirectory(entry.path())) continue;
        if (!original
            && !expected.stream().anyMatch(e -> e.path().equals(entry.path() + "/assembly.ae"))
            && !entry.path().equals(".ae-world")) continue;
        roots.add(entry.path());
      }
    }
    if (original) {
      roots.addAll(List.of(".ae", "data", "index", "receipts"));
      for (String path : org.assemblyengine.engine.language.SiteDirectory.list(location)) {
        if (!known.contains(path)) throw new IOException("Unexpected original design: " + path);
      }
    } else roots.addAll(List.of(".ae", "index", "receipts"));
    checkRoots(location, known, roots);
  }

  /// Only the original writer locks and the active receipt fence can be outside the inventory.
  private static void checkRoots(
      Path location, java.util.Set<String> known, java.util.Set<String> roots) throws IOException {
    for (String folder : roots) {
      Path directory = location.resolve(folder);
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) continue;
      try (var paths = Files.walk(directory)) {
        for (Path path : paths.toList()) {
          String name = org.assemblyengine.engine.language.SiteDirectory.relative(location, path);
          if (known.contains(name)
              || SiteInventory.incidental(name)
              || name.equals(Journal.FENCE)
              || name.equals("receipts")) continue;
          throw new IOException("Unexpected managed entry: " + name);
        }
      }
    }
  }

  /// Directory entries must survive before the decision can make their payloads authoritative.
  private void syncDirectories(Path directory) throws IOException {
    try (var paths = Files.walk(directory)) {
      for (Path path :
          paths
              .filter(file -> Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS))
              .sorted(java.util.Comparator.reverseOrder())
              .toList()) disk.force(path);
    }
  }
}
