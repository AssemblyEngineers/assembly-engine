package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.Progress;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.store.FileDurability;
import org.jspecify.annotations.Nullable;

/// A verified completion directory separates final evidence deletion from an unfinished operation.
final class Completion {
  private static final String JOURNAL = "journal.json";
  private static final String PROGRESS = "progress.json";
  private static final String COMPLETE = "complete.json";
  private static final Set<String> FILES = Set.of(JOURNAL, PROGRESS, COMPLETE);

  private Completion() {}

  static Path path(Path root) {
    return root.resolveSibling("." + root.getFileName() + Journal.MARKER + ".complete");
  }

  /// The final record binds both durable pages and the exact verified outcome, even after either
  /// page has been deleted. Move the whole sibling once so an orphan page cannot mimic preparation.
  static void finish(Journal journal, List<ArchiveEntry> inventory, Transaction.Boundary boundary)
      throws IOException {
    Path sibling = journal.sibling;
    Path completed = path(journal.root);
    if (!Files.notExists(completed, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Competing completion directory.");
    }
    checkFiles(sibling);
    Path record = sibling.resolve(COMPLETE);
    var progress = sibling.resolve(PROGRESS);
    String page = Files.notExists(progress, LinkOption.NOFOLLOW_LINKS) ? "" : fingerprint(progress);
    var fields =
        new LinkedHashMap<String, JsonValue>(
            Map.of(
                "root",
                new JsonString(journal.root.toString()),
                "journal",
                new JsonString(fingerprint(sibling.resolve(JOURNAL))),
                "progress",
                new JsonString(page),
                "temporary",
                Conversion.paths(journal.temporary),
                "lock",
                new JsonString(OperationLock.requireIdentity(journal.root)),
                "root_identity",
                new JsonString(LockedInput.identity(journal.root)),
                "target",
                new JsonArray(inventory.stream().map(ArchiveEntry::json).toList())));
    var original = journal.originalAccept();
    if (original != null) fields.put("accept", original.json());
    var data = new JsonObject(fields);
    var expected =
        CanonicalJson.write(
            new JsonObject(
                Map.of("completion", data, "seal", new JsonString(Fingerprint.of(data).text()))));
    if (Files.notExists(record, LinkOption.NOFOLLOW_LINKS)) {
      journal.disk.write(record, expected, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      journal.disk.force(sibling);
    } else if (!java.util.Arrays.equals(expected, Files.readAllBytes(record))) {
      throw new IOException("Changed completion record.");
    }
    Files.move(sibling, completed, StandardCopyOption.ATOMIC_MOVE);
    journal.disk.syncParent(completed);
    boundary.reached(Transaction.Point.RETIRED);
    cleanup(journal.root, boundary, journal.disk, Count.SKIP);
  }

  /// The remaining files must be a suffix of the deletion order and the target must still match.
  static void recover(Path root, Transaction.Boundary boundary) throws IOException {
    recover(root, boundary, (_, _) -> {});
  }

  /// Report the original count only after the outstanding removals have succeeded.
  static void recover(Path root, Transaction.Boundary boundary, Progress progress)
      throws IOException {
    AcceptLock.checkPending(root);
    Path file = path(root).resolve(COMPLETE);
    @Nullable ArchiveEntry original = null;
    if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      checkFiles(path(root));
      original = originalAccept(record(root, Files.readAllBytes(file)));
    }
    try (var accept = AcceptLock.recover(root, original)) {
      accept.verify(root);
      recoverLocked(root, boundary, progress);
    }
  }

  /// Even after the temporary index lock is retired, keep excluding Studio through cleanup.
  private static void recoverLocked(Path root, Transaction.Boundary boundary, Progress progress)
      throws IOException {
    Removed removed;
    if (Files.notExists(root.resolve(Journal.LOCK), LinkOption.NOFOLLOW_LINKS)) {
      removed = cleanup(root, boundary, FileDurability.SYSTEM, Count.READ);
    } else {
      try (var lock = OperationLock.existing(root)) {
        removed = cleanup(root, boundary, FileDurability.SYSTEM, Count.READ);
        lock.resume(removed.temporary());
      }
    }
    removed
        .inputs()
        .ifPresent(total -> {
          for (int done = 1; done < total; done++) progress.reached(done, total);
          progress.reached(total, total);
        });
  }

  /// Only recovery needs to read the inventory again before the journal is retired.
  private enum Count {
    SKIP,
    READ
  }

  /// The retired paths and, while the journal survives, the original entry count.
  private record Removed(List<String> temporary, OptionalInt inputs) {}

  /// The target inventory cannot stand in for the original inputs after journal retirement.
  private static OptionalInt inputCount(Path journal, JsonObject data) {
    if (!Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS)) return OptionalInt.empty();
    try {
      byte[] bytes = Files.readAllBytes(journal);
      if (new JsonString(Fingerprint.of(bytes).text()).equals(data.members().get("journal"))
          && CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted
          && accepted.value() instanceof JsonObject fields
          && fields.members().get("before") instanceof JsonArray before) {
        return OptionalInt.of(before.elements().size());
      }
    } catch (IOException _) {
      // An unavailable count must not change the decision to recover.
      return OptionalInt.empty();
    }
    return OptionalInt.empty();
  }

  /// Validate the completed target before resuming deletion at a surviving page.
  private static Removed cleanup(
      Path root, Transaction.Boundary boundary, FileDurability disk, Count countInputs)
      throws IOException {
    Path completed = path(root);
    if (!Files.isDirectory(completed, LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(
            root.resolveSibling("." + root.getFileName() + Journal.MARKER),
            LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(root.resolve(Journal.FENCE), LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(root.resolve(Journal.MARKER), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Ambiguous completion directory.");
    }
    checkFiles(completed);
    Path record = completed.resolve(COMPLETE);
    Removed removed = new Removed(List.of(), OptionalInt.empty());
    if (Files.exists(record, LinkOption.NOFOLLOW_LINKS)) {
      removed = removeEvidence(root, record, boundary, disk, countInputs);
    } else {
      try (var files = Files.list(completed)) {
        if (files.findAny().isPresent()) throw new IOException("Missing completion record.");
      }
    }
    Files.delete(completed);
    disk.syncParent(completed);
    return removed;
  }

  /// Serialize cleanup on the existing record across retirement of the temporary index lock.
  private static Removed removeEvidence(
      Path root, Path record, Transaction.Boundary boundary, FileDurability disk, Count countInputs)
      throws IOException {
    Path completed = path(root);
    try (var channel =
            java.nio.channels.FileChannel.open(
                record,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
                LinkOption.NOFOLLOW_LINKS);
        var lock = channel.tryLock()) {
      if (lock == null) throw new IOException("Completion is busy.");
      var data = read(root, java.nio.channels.Channels.newInputStream(channel).readAllBytes());
      var temporary = Journal.temporary(data);
      Path page = completed.resolve(PROGRESS);
      Path journal = completed.resolve(JOURNAL);
      if (Files.exists(page, LinkOption.NOFOLLOW_LINKS)
          && !Files.exists(journal, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Progress without a journal.");
      }
      verify(data, page, "progress");
      verify(data, journal, "journal");
      var inputs = countInputs == Count.READ ? inputCount(journal, data) : OptionalInt.empty();
      remove(page, Transaction.Point.PROGRESS_REMOVED, boundary, disk);
      remove(journal, Transaction.Point.JOURNAL_REMOVED, boundary, disk);
      OperationLock.retire(root, temporary, disk);
      boundary.reached(Transaction.Point.LOCK_RETIRED);
      remove(record, Transaction.Point.RECORD_REMOVED, boundary, disk);
      return new Removed(temporary, inputs);
    } catch (java.nio.channels.OverlappingFileLockException busy) {
      throw new IOException("Completion is busy.", busy);
    }
  }

  /// The final removal order survives a restart between any two successful deletions.
  private static void remove(
      Path file, Transaction.Point point, Transaction.Boundary boundary, FileDurability disk)
      throws IOException {
    if (Files.deleteIfExists(file)) {
      disk.syncParent(file);
      boundary.reached(point);
    }
  }

  /// Bind the stationary lock to the record even after the original inventory is retired.
  private static @Nullable ArchiveEntry originalAccept(JsonObject data) throws IOException {
    var value = data.members().get("accept");
    if (value == null) return null;
    var entry = ArchiveEntry.parse(value);
    if (!entry.path().equals(AcceptLock.FILE) || entry.fingerprint().isEmpty()) {
      throw new IOException("Invalid completion accept lock.");
    }
    return entry;
  }

  /// Read the sealed record before deciding whether the accept lock may be created.
  private static JsonObject record(Path root, byte[] record) throws IOException {
    if (!(CanonicalJson.read(record) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject wrapper)
        || !wrapper.members().keySet().equals(Set.of("completion", "seal"))
        || !(wrapper.members().get("completion") instanceof JsonObject data)
        || !new JsonString(Fingerprint.of(data).text()).equals(wrapper.members().get("seal"))
        || !validFields(data)
        || !new JsonString(root.toString()).equals(data.members().get("root"))
        || !new JsonString(LockedInput.identity(root)).equals(data.members().get("root_identity"))
        || !(data.members().get("target") instanceof JsonArray)) {
      throw new IOException("Invalid completion evidence.");
    }
    return data;
  }

  /// Older completion records have no separate stationary accept entry.
  private static boolean validFields(JsonObject data) {
    var fields = new java.util.LinkedHashSet<>(data.members().keySet());
    fields.remove("accept");
    return fields.equals(
        Set.of("root", "journal", "progress", "target", "temporary", "lock", "root_identity"));
  }

  /// Recheck the outcome under exclusion before removing any remaining evidence.
  private static JsonObject read(Path root, byte[] bytes) throws IOException {
    var data = record(root, bytes);
    var array = (JsonArray) Objects.requireNonNull(data.members().get("target"));
    AcceptLock.checkOriginal(root, originalAccept(data));
    var entries = new ArrayList<ArchiveEntry>();
    for (var entry : array.elements()) entries.add(ArchiveEntry.parse(entry));
    ArchiveEntry.validate(entries);
    var temporary = Journal.temporary(data);
    checkLock(root, data, temporary);
    if (entries.stream().anyMatch(e -> temporary.contains(e.path()))) {
      throw new IOException("A temporary lock would remove an original input.");
    }
    Transaction.verify(root, entries);
    return data;
  }

  /// Only an already retired temporary lock may be absent after both pages are gone.
  private static void checkLock(Path root, JsonObject data, List<String> temporary)
      throws IOException {
    if (!Files.notExists(root.resolve(Journal.LOCK), LinkOption.NOFOLLOW_LINKS)) {
      if (!new JsonString(OperationLock.requireIdentity(root)).equals(data.members().get("lock"))) {
        throw new IOException("Changed completion lock.");
      }
      return;
    }
    if (!temporary.contains(Journal.LOCK)
        || !(data.members().get("lock") instanceof JsonString)
        || !Files.notExists(path(root).resolve(JOURNAL), LinkOption.NOFOLLOW_LINKS)
        || !Files.notExists(path(root).resolve(PROGRESS), LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Changed completion lock.");
    }
  }

  /// A present page must still match the exact version bound at final publication.
  private static void verify(JsonObject data, Path file, String key) throws IOException {
    if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)
        && !new JsonString(fingerprint(file)).equals(data.members().get(key))) {
      throw new IOException("Changed completion evidence: " + file.getFileName());
    }
  }

  /// Reject foreign files, links or directories instead of erasing an unrecognized tree.
  private static void checkFiles(Path directory) throws IOException {
    if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Unsafe completion directory.");
    }
    try (var paths = Files.list(directory)) {
      for (var path : paths.toList()) {
        if (!FILES.contains(path.getFileName().toString())
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
          throw new IOException("Unexpected completion evidence: " + path.getFileName());
        }
      }
    }
  }

  private static String fingerprint(Path path) throws IOException {
    try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
      return Fingerprint.of(input).text();
    }
  }
}
