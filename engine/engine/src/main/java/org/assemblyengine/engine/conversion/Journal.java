package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.conversion.evidence.SiteInventory;
import org.assemblyengine.engine.store.FileDurability;
import org.jspecify.annotations.Nullable;

/// The only persistent transaction state. Recompute every allowed move from the two inventories
/// before accepting a journal, so a damaged record cannot choose an arbitrary destination.
final class Journal {
  static final String MARKER = ".ae-conversion";
  static final String FENCE = "receipts/" + MARKER;
  static final String LOCK = LockedInput.LOCK;
  private static final Set<String> FIELDS =
      Set.of("format", "direction", "root", "before", "after", "moves", "fence", "cleanup");
  final FileDurability disk;

  /// A path pair is relative to the parent of the named root and sibling.
  record Move(String source, String destination, ArchiveEntry entry) {
    /// Only the expected fingerprint or an empty directory is allowed at either endpoint.
    JsonValue json() {
      return new JsonArray(
          List.of(
              new JsonString(source),
              new JsonString(destination),
              entry
                  .fingerprint()
                  .<JsonValue>map(d -> new JsonString(d.text()))
                  .orElse(JsonNull.NULL)));
    }
  }

  /// A prepare cursor counts quarantined inputs. A commit cursor counts published outputs.
  enum Phase {
    STAGING,
    PREPARE,
    COMMIT,
    CLEANUP,
    COMPLETE
  }

  final Path root;
  final Path sibling;

  /// Directions have different staging rules so no runnable old site is created.
  enum Direction {
    CONVERT,
    UNDO
  }

  final Direction direction;
  final List<ArchiveEntry> before;
  final List<ArchiveEntry> after;
  final List<Move> quarantine;
  final List<Move> publication;
  final List<Move> cleanup;
  private final byte[] fixed;
  private final Fingerprint identity;
  private final Set<String> retained;
  final List<String> temporary;
  Phase phase = Phase.STAGING;
  int cursor;
  boolean intent;
  private Transaction.Boundary boundary = _ -> {};

  void observe(Transaction.Boundary events) {
    boundary = events;
  }

  /// Generate immutable, confined names and order the two move sequences independently.
  Journal(Path root, Direction direction, List<ArchiveEntry> before, List<ArchiveEntry> after)
      throws IOException {
    this(root, direction, before, after, List.of());
  }

  /// Remember exactly which lock paths were absent before this operation acquired its lock.
  Journal(
      Path root,
      Direction direction,
      List<ArchiveEntry> before,
      List<ArchiveEntry> after,
      List<String> temporary)
      throws IOException {
    this(root, direction, before, after, temporary, FileDurability.SYSTEM);
  }

  /// Keep the same persistence boundary for every page and every move in this transaction.
  Journal(
      Path root,
      Direction direction,
      List<ArchiveEntry> before,
      List<ArchiveEntry> after,
      List<String> temporary,
      FileDurability disk)
      throws IOException {
    this.disk = disk;
    this.root = root;
    this.sibling = root.resolveSibling("." + root.getFileName() + MARKER);
    this.direction = direction;
    this.before = List.copyOf(before);
    this.after = List.copyOf(after);
    this.temporary = List.copyOf(temporary);
    if (!List.of(".ae", ".ae/index", LOCK).containsAll(temporary)
        || temporary.stream().distinct().count() != temporary.size()
        || before.stream().anyMatch(e -> temporary.contains(e.path()))
        || after.stream().anyMatch(e -> temporary.contains(e.path()))) {
      throw new IOException("Invalid temporary lock paths.");
    }
    ArchiveEntry.validate(before);
    ArchiveEntry.validate(after);
    AcceptLock.checkInventory(before);
    AcceptLock.checkInventory(after);
    ArchiveEntry.checkPath(root.getFileName().toString());
    var parents = new java.util.LinkedHashSet<String>();
    for (var entry : before) if (entry.fingerprint().isEmpty()) parents.add(entry.path());
    var surviving = new java.util.LinkedHashSet<String>();
    for (var entry : after)
      if (entry.fingerprint().isEmpty() && parents.contains(entry.path())) {
        surviving.add(entry.path());
      }
    if (direction == Direction.UNDO) retainAssemblyLock(surviving);
    retained = Set.copyOf(surviving);
    quarantine = quarantine();
    publication = publication();
    cleanup = cleanup();
    fixed = fixedFields();
    identity = Fingerprint.of(fixed);
  }

  /// The original site is the source of conversion and the destination of undo.
  @Nullable ArchiveEntry originalAccept() {
    var original = direction == Direction.CONVERT ? before : after;
    return original.stream()
        .filter(entry -> entry.path().equals(AcceptLock.FILE))
        .findFirst()
        .orElse(null);
  }

  /// Keep the old client's lock and its parent directories in place during undo. The complete
  /// pre-undo inventory still seals these entries for recovery.
  private void retainAssemblyLock(Set<String> surviving) {
    for (var entry : before) {
      String path = entry.path();
      if (!path.endsWith("/assembly.ae") || path.indexOf('/') != path.lastIndexOf('/')) continue;
      String assembly = path.substring(0, path.indexOf('/'));
      for (var candidate : before) {
        if (!SiteInventory.assemblyLock(assembly, candidate)) continue;
        surviving.add(assembly);
        surviving.add(candidate.path());
      }
    }
  }

  /// The fence parent and the legacy lock stay in the exposed tree throughout the transition.
  private boolean stationary(String path) {
    return SiteInventory.incidental(path) || path.equals("receipts") || retained.contains(path);
  }

  /// Quarantine children before their directories. Plans and receipts leave first.
  private List<Move> quarantine() {
    var moves = new ArrayList<Move>();
    for (int priority = 0; priority < 2; priority++) {
      for (int index = before.size() - 1; index >= 0; index--) {
        var entry = before.get(index);
        String path = entry.path();
        if (stationary(path)) continue;
        boolean first = path.startsWith("receipts/") || path.startsWith(".ae/plans/");
        if (first != (priority == 0)) continue;
        moves.add(
            new Move(
                root.getFileName() + "/" + path, sibling.getFileName() + "/old-" + index, entry));
      }
    }
    return List.copyOf(moves);
  }

  /// Create parents first and expose the selected header only as the final publication.
  private List<Move> publication() {
    var moves = new ArrayList<Move>();
    String header = direction == Direction.UNDO ? "site.ae" : "world.ae";
    for (int index = 0; index < after.size(); index++) {
      var entry = after.get(index);
      if (stationary(entry.path())) continue;
      String source = sibling.getFileName() + "/stage/" + slot(index);
      var move = new Move(source, root.getFileName() + "/" + entry.path(), entry);
      if (entry.path().equals(header)) continue;
      moves.add(move);
    }
    int last = 0;
    while (last < after.size() && !after.get(last).path().equals(header)) last++;
    if (last == after.size()) throw new IllegalArgumentException("Missing target header.");
    moves.add(
        new Move(
            sibling.getFileName() + "/stage/" + slot(last),
            root.getFileName() + "/" + header,
            after.get(last)));
    return List.copyOf(moves);
  }

  /// A staged directory is an empty numbered slot, separate from the checked projection.
  String slot(int index) {
    var entry = after.get(index);
    if (entry.fingerprint().isEmpty()) return "directory-" + index;
    return direction == Direction.UNDO ? "file-" + index : entry.path();
  }

  /// Cleanup is deepest first. An original directory in quarantine is already empty.
  private List<Move> cleanup() {
    var result = new ArrayList<>(quarantine);
    result.sort(
        java.util.Comparator.comparingInt((Move move) -> move.entry().path().split("/", -1).length)
            .reversed());
    return List.copyOf(result);
  }

  /// Sync the complete immutable record once. Each subsequent announcement replaces only progress.
  Fingerprint save() throws IOException {
    Path journal = sibling.resolve("journal.json");
    if (Files.notExists(journal, LinkOption.NOFOLLOW_LINKS)) {
      if (phase != Phase.STAGING) throw new IOException("Missing conversion journal.");
      disk.write(journal, fixed, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      disk.force(sibling);
    }
    Path next = sibling.resolve("progress.next");
    disk.write(
        next,
        CanonicalJson.write(progress()),
        StandardOpenOption.CREATE_NEW,
        StandardOpenOption.WRITE);
    boundary.reached(Transaction.Point.PAGE_SYNCED);
    Files.move(
        next,
        sibling.resolve("progress.json"),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
    disk.force(sibling);
    return identity;
  }

  /// The complete before and after inventories and ordered paths never change during execution.
  private byte[] fixedFields() throws IOException {
    var values = new java.util.LinkedHashMap<String, JsonValue>();
    values.put("format", new JsonInteger(2));
    values.put("direction", new JsonString(direction == Direction.UNDO ? "undo" : "convert"));
    values.put("root", new JsonString(root.toString()));
    values.put("before", new JsonArray(before.stream().map(ArchiveEntry::json).toList()));
    values.put("after", new JsonArray(after.stream().map(ArchiveEntry::json).toList()));
    values.put(
        "moves",
        new JsonArray(
            java.util.stream.Stream.concat(quarantine.stream(), publication.stream())
                .map(Move::json)
                .toList()));
    values.put("cleanup", new JsonArray(cleanup.stream().map(Move::json).toList()));
    values.put(
        "fence",
        new JsonObject(
            Map.of(
                "path",
                new JsonString(FENCE),
                "marker",
                new JsonString(sibling.getFileName().toString()),
                "lock",
                new JsonString(LockedInput.identity(root.resolve(LOCK))),
                "root_identity",
                new JsonString(LockedInput.identity(root)),
                "temporary",
                Conversion.paths(temporary),
                "parent",
                new org.assemblyengine.canonical.json.JsonString(
                    before.stream().anyMatch(e -> e.path().equals("receipts"))
                        ? "present"
                        : "absent"))));
    return CanonicalJson.write(new JsonObject(values));
  }

  /// Bind every intent and cursor to the complete immutable record and its exact decision.
  private JsonObject progress() {
    return progress(phase, cursor, intent ? current().json() : JsonNull.NULL);
  }

  /// The same codec represents the durable page and each possible unpublished successor.
  private JsonObject progress(Phase phase, int cursor, JsonValue intent) {
    var fields = new java.util.LinkedHashMap<String, JsonValue>();
    fields.put("journal", new JsonString(identity.text()));
    fields.put("cursor", new JsonInteger(cursor));
    fields.put("phase", new JsonString(phase.name()));
    fields.put(
        "decision",
        new JsonString(phase == Phase.STAGING || phase == Phase.PREPARE ? "prepare" : "commit"));
    fields.put("intent", intent);
    fields.put("seal", new JsonString(Fingerprint.of(new JsonObject(fields)).text()));
    return new JsonObject(fields);
  }

  /// Reconstruct progress from canonical bytes, refusing damaged fields even if the names resolve.
  static Journal read(Path root) throws IOException {
    Path sibling = root.resolveSibling("." + root.getFileName() + MARKER);
    Path record = sibling.resolve("journal.json");
    if (!Files.isDirectory(sibling, LinkOption.NOFOLLOW_LINKS)
        || !Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Missing conversion journal.");
    }
    byte[] bytes = Files.readAllBytes(record);
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)
        || !object.members().keySet().equals(FIELDS)
        || !(object.members().get("direction") instanceof JsonString direction)) {
      throw new IOException("Invalid conversion journal.");
    }
    try {
      var journal =
          new Journal(
              root,
              direction.value().equals("undo") ? Direction.UNDO : Direction.CONVERT,
              parse(object, "before"),
              parse(object, "after"),
              temporary(object.members().get("fence")));
      if (!java.util.Arrays.equals(journal.fixed, bytes))
        throw new IOException("Inconsistent conversion journal.");
      journal.readProgress();
      return journal;
    } catch (ArithmeticException | IllegalArgumentException invalid) {
      throw new IOException("Invalid conversion journal.", invalid);
    }
  }

  /// Only the exact legacy lock and its two parents may be retired after a restart.
  static List<String> temporary(@org.jspecify.annotations.Nullable JsonValue value)
      throws IOException {
    if (!(value instanceof JsonObject object)
        || !(object.members().get("temporary") instanceof JsonArray paths)) {
      throw new IOException("Missing temporary lock paths.");
    }
    var result = new ArrayList<String>();
    for (var item : paths.elements()) {
      if (!(item instanceof JsonString text)
          || !List.of(".ae", ".ae/index", LOCK).contains(text.value())) {
        throw new IOException("Invalid temporary lock path.");
      }
      result.add(text.value());
    }
    if (result.stream().distinct().count() != result.size())
      throw new IOException("Duplicate lock paths.");
    return List.copyOf(result);
  }

  /// No progress means no exposed change. A missing or inconsistent page cannot imply a commit.
  private void readProgress() throws IOException {
    Path record = sibling.resolve("progress.json");
    if (Files.notExists(record, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.notExists(root.resolve(FENCE), LinkOption.NOFOLLOW_LINKS)
          || !Files.notExists(root.resolve(MARKER), LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Missing progress for a fenced operation.");
      }
      return;
    }
    if (!Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)
        || !(CanonicalJson.read(Files.readAllBytes(record)) instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)
        || !(object.members().get("phase") instanceof JsonString state)
        || !(object.members().get("cursor") instanceof JsonInteger count)) {
      throw new IOException("Invalid conversion progress.");
    }
    phase = Phase.valueOf(state.value());
    cursor = Math.toIntExact(count.value());
    intent = object.members().get("intent") != JsonNull.NULL;
    if (cursor < 0
        || cursor > sequence().size()
        || (intent && cursor == sequence().size())
        || !progress().equals(object)) {
      throw new IOException("Inconsistent conversion progress.");
    }
  }

  /// An atomic replacement may have stopped with a synced, unpublished next page. Validate its
  /// identity and narrow transition before discarding it, never promoting its decision.
  void discardUnpublished() throws IOException {
    Path next = sibling.resolve("progress.next");
    if (Files.notExists(next, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isRegularFile(next, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Unsafe pending progress page.");
    }
    byte[] pending = Files.readAllBytes(next);
    if (!successors().stream()
        .anyMatch(value -> java.util.Arrays.equals(CanonicalJson.write(value), pending))) {
      throw new IOException("Unrecognized pending progress page.");
    }
    Files.delete(next);
    disk.force(sibling);
  }

  /// Generate only valid neighboring pages from the durable cursor and current decision.
  private List<JsonObject> successors() {
    var result = new ArrayList<JsonObject>();
    result.add(progress());
    if (intent) {
      result.add(progress(phase, cursor + 1, JsonNull.NULL));
      if (phase == Phase.PREPARE) result.add(progress(phase, cursor, JsonNull.NULL));
    } else {
      if (cursor < sequence().size()) result.add(progress(phase, cursor, current().json()));
      if (phase == Phase.PREPARE && cursor > 0) {
        result.add(progress(phase, cursor - 1, sequence().get(cursor - 1).json()));
      }
      if (phase == Phase.PREPARE && cursor == 0) {
        result.add(progress(Phase.STAGING, 0, JsonNull.NULL));
      }
      if (cursor == sequence().size()) {
        Phase next =
            switch (phase) {
              case STAGING -> Phase.PREPARE;
              case PREPARE -> Phase.COMMIT;
              case COMMIT -> Phase.CLEANUP;
              case CLEANUP, COMPLETE -> Phase.COMPLETE;
            };
        result.add(progress(next, 0, JsonNull.NULL));
      }
    }
    return List.copyOf(result);
  }

  /// Parse only the fixed inventory format that was used by the checked archive.
  private static List<ArchiveEntry> parse(JsonObject object, String key) throws IOException {
    if (!(object.members().get(key) instanceof JsonArray array))
      throw new IOException("Missing inventory.");
    var result = new ArrayList<ArchiveEntry>();
    for (var value : array.elements()) result.add(ArchiveEntry.parse(value));
    return List.copyOf(result);
  }

  /// The cursor applies only to the current phase's sequence.
  List<Move> sequence() {
    return switch (phase) {
      case PREPARE -> quarantine;
      case COMMIT -> publication;
      case CLEANUP -> cleanup;
      case STAGING, COMPLETE -> List.of();
    };
  }

  Move current() {
    return sequence().get(cursor);
  }

  /// The caller must complete the preceding phase before a durable change of decision.
  void advance(Phase next) throws IOException {
    phase = next;
    cursor = 0;
    intent = false;
    save();
  }
}
