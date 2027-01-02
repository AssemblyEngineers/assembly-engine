package org.assemblyengine.engine.history;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.ElementScope;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.jspecify.annotations.Nullable;

/// Reports the first operation requiring settlement without opening a writer or contacting a
/// server.
public record PendingOperation(String operation, String path) {
  /// A broken receipt prevents the scan from establishing whether the world is settled.
  public static final class InvalidReceipt extends IOException {
    private static final long serialVersionUID = 1L;
    private final String path;
    private final Cause cause;

    private InvalidReceipt(String path, Cause cause, String reason) {
      super(path + " " + reason);
      this.path = path;
      this.cause = cause;
    }

    /// The offending entry or file, relative to the world root.
    public String path() {
      return path;
    }

    /// Both the inspection verdict and the finding name the same defect.
    public String reason() {
      return Objects.requireNonNull(getMessage());
    }
  }

  /// Writers need the same finding whether they are publishing a plan or starting a transaction.
  public static Optional<Finding> preflight(WorldView layout) throws EngineIoException {
    try {
      return read(List.of(layout), Purpose.WRITE)
          .map(operation ->
              new Finding.Named(
                  Code.INDEX,
                  Cause.PENDING,
                  new Place.WholeFile(operation.path()),
                  operation.operation() + " requires ae world settle"));
    } catch (InvalidReceipt invalid) {
      return Optional.of(
          new Finding.Named(
              Code.APPLY_RECEIPTS,
              invalid.cause,
              new Place.WholeFile(invalid.path),
              invalid.reason()));
    } catch (IOException failure) {
      throw new EngineIoException(".ae-world", "reading pending work", failure);
    }
  }

  /// A recovery journal takes precedence over the receipt it may finish.
  public static Optional<PendingOperation> read(WorldView layout) throws IOException {
    return readAll(List.of(layout));
  }

  /// Inspect the shared receipt sequence without selecting an assembly for the caller.
  public static Optional<PendingOperation> readAll(List<? extends WorldView> views)
      throws IOException {
    return read(views, Purpose.INSPECT);
  }

  /// A shared publication cannot have started beside another unfinished operation. Check the rest
  /// of the sequence under the world lock before acting on its own decision.
  public static Optional<PendingOperation> competingWithPublication(WorldView layout)
      throws IOException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      throw new IllegalArgumentException("Expected shared_claims.");
    }
    return read(List.of(layout), Purpose.RECOVER_PUBLICATION);
  }

  /// Only writers require a declared imported history to be present.
  private enum Purpose {
    INSPECT,
    WRITE,
    RECOVER_PUBLICATION
  }

  /// Inspection can identify a world from its headers alone. Writers require the imported history.
  private static Optional<PendingOperation> read(List<? extends WorldView> views, Purpose purpose)
      throws IOException {
    var layout = checkedWorld(views);
    long last =
        layout
            .origin()
            .flatMap(origin -> origin.declaration().legacyHistory())
            .map(WorldView.LegacyHistory::receipts)
            .orElse(0L);
    var imported = imported(layout);

    var journal = pendingJournal(layout, purpose);
    if (journal.isPresent()) return journal;
    String base = ReceiptStore.directory(layout);
    Path entries = layout.root().resolve(base);
    if (Files.notExists(entries, LinkOption.NOFOLLOW_LINKS)) {
      if (purpose != Purpose.INSPECT || imported != null) checkImported(base, 0, last);
      return Optional.empty();
    }
    if (!Files.readAttributes(entries, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isDirectory()) {

      throw invalidDirectory(layout, base, "is not a directory");
    }
    int count = 0;
    try (var files = Files.list(entries)) {
      var directories = files.sorted().toList();
      if (imported != null) checkPrefix(base, directories, last);
      for (Path directory : directories) {
        String id = directory.getFileName().toString();
        if (!ReceiptStore.isReceiptId(id)
            || !Files.readAttributes(
                    directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                .isDirectory()) {
          throw invalidDirectory(layout, base + "/" + id, "is not a receipt directory");
        }
        String expected = ReceiptStore.idOf(++count);
        if (!id.equals(expected)) {
          throw new InvalidReceipt(base + "/" + id, Cause.MISNAMED, "is not the id " + expected);
        }
        Optional<PendingOperation> pending =
            receipt(layout, base + "/" + id + "/receipt.json", id, last, imported);
        if (pending.isPresent()) return pending;
      }
    }
    checkImported(base, count, last);
    return Optional.empty();
  }

  /// Ordinary worlds report directory faults as pending-work I/O errors. Feature readers also need
  /// the offending path to identify invalid history evidence.
  private static IOException invalidDirectory(WorldView layout, String path, String reason) {
    if (layout.features().isEmpty()) {
      return new IOException("Invalid receipt directory at " + layout.root().resolve(path));
    }
    return new InvalidReceipt(path, Cause.WRONG_FILES, reason);
  }

  /// A converted world needs its checked baseline even when the original sequence was empty.
  private static @Nullable ConversionInventory imported(WorldView layout) throws IOException {
    if (layout.features().isEmpty() || layout.origin().isEmpty()) return null;
    return ConversionInventory.read(layout)
        .orElseThrow(
            () -> new InvalidReceipt(Baseline.PATH, Cause.WRONG_FILES, "is missing or invalid"));
  }

  /// Shared planning checks receipt settlement with the declarations reader under the same lock.
  public static Optional<PendingOperation> planningJournal(WorldView world) throws IOException {
    imported(world);
    return pendingJournal(world, Purpose.INSPECT);
  }

  /// A pending publication or index change takes precedence over the receipt sequence.
  private static Optional<PendingOperation> pendingJournal(WorldView layout, Purpose purpose)
      throws IOException {
    var publication = sharedPublication(layout, purpose);
    if (publication.isPresent()) return publication;
    for (var marker :
        List.of(
            new PendingOperation("publish", PlanPaths.pending(layout)),
            new PendingOperation("index", IndexReader.pending(layout)))) {
      Path file = layout.root().resolve(marker.path());
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
      requireRegular(file);
      return Optional.of(marker);
    }
    return Optional.empty();
  }

  /// Only an opted-in world recognizes the decision. Inspection needs its location, not its
  /// contents, so even an unreadable decision can direct the user to settlement.
  private static Optional<PendingOperation> sharedPublication(WorldView layout, Purpose purpose)
      throws InvalidReceipt {
    if (purpose == Purpose.RECOVER_PUBLICATION
        || !layout.features().contains(WorldFormat.SHARED_CLAIMS)) return Optional.empty();
    Path marker = layout.root().resolve(PlanPaths.SHARED_PENDING);
    if (Files.notExists(marker, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)) {
      throw new InvalidReceipt(
          PlanPaths.SHARED_PENDING, Cause.WRONG_FILES, "is not a regular file");
    }
    return Optional.of(new PendingOperation("publish", PlanPaths.SHARED_PENDING));
  }

  /// A surviving later receipt cannot stand in for a missing earlier one. Check the whole imported
  /// prefix before a pending operation can interrupt the scan.
  private static void checkPrefix(String base, List<Path> directories, long last)
      throws InvalidReceipt {
    int count = 0;
    for (Path directory : directories) {
      if (count == last) break;
      if (!directory.getFileName().toString().equals(ReceiptStore.idOf(count + 1))) break;
      count++;
    }
    checkImported(base, count, last);
  }

  /// The conversion record also detects a missing final entry with no later ID to expose the gap.
  private static void checkImported(String base, int count, long imported) throws InvalidReceipt {
    if (count < imported) {
      throw new InvalidReceipt(
          base + "/" + ReceiptStore.idOf(count + 1), Cause.WRONG_FILES, "is missing");
    }
  }

  /// Every view must come from the same validated world declaration.
  private static WorldView checkedWorld(List<? extends WorldView> views) {
    var layout = views.getFirst();
    for (var view : views) {
      OpenedWorld.requireValidated(view);
      if (!view.root().equals(layout.root())
          || !view.world().equals(layout.world())
          || !view.features().equals(layout.features())) {
        throw new IllegalArgumentException("Expected assemblies of one world.");
      }
    }
    return layout;
  }

  /// Compare the exact bytes inspected for settlement against the sealed history prefix.
  private static void checkImported(
      WorldView layout, ConversionInventory inventory, String id, long last, byte[] bytes)
      throws IOException {
    if (Long.parseLong(id.substring(2)) > last) return;
    String path = ReceiptStore.directory(layout) + "/" + id + "/receipt.json";
    if (!Fingerprint.of(bytes).text().equals(inventory.files().get(path))) {
      throw new InvalidReceipt(path, Cause.WRONG_FILES, "differs from the imported receipt");
    }
  }

  /// A linked marker or receipt cannot establish a pending operation in this world.
  private static void requireRegular(Path file) throws IOException {
    if (!Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isRegularFile()) {
      throw new IOException("Expected a regular file at " + file);
    }
  }

  /// Check imported bytes against the sealed inventory before interpreting the receipt.
  private static Optional<PendingOperation> receipt(
      WorldView layout, String path, String id, long last, @Nullable ConversionInventory imported)
      throws IOException {
    Path file = layout.root().resolve(path);
    byte[] bytes;
    try {
      requireRegular(file);
      bytes = HistoryReads.read(file);
      if (imported != null) checkImported(layout, imported, id, last, bytes);
    } catch (NoSuchFileException missing) {
      throw new InvalidReceipt(path, Cause.WRONG_FILES, "is missing");
    }
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(var value))) {
      throw new InvalidReceipt(path, Cause.NOT_CANONICAL, "is not canonical JSON");
    }
    if (!(value instanceof JsonObject object)) {
      throw new InvalidReceipt(path, Cause.INVALID_MEMBERS, "must be a JSON object");
    }
    var fields = object.members();
    if (!(fields.get("receipt_id") instanceof JsonString declared)
        || !ReceiptStore.isReceiptId(declared.value())) {
      throw new InvalidReceipt(path, Cause.INVALID_MEMBERS, "must have a valid receipt_id");
    }
    if (!id.equals(declared.value())) {
      throw new InvalidReceipt(
          path, Cause.MISNAMED, "names " + declared.value() + " instead of " + id);
    }
    if (!(fields.get("kind") instanceof JsonString kind)
        || !List.of("apply", "rollback").contains(kind.value())
        || !(fields.get("state") instanceof JsonString state)
        || !identity(layout, file, id, fields, last)) {
      throw new InvalidReceipt(
          path, Cause.INVALID_MEMBERS, "has an invalid receipt identity or state");
    }
    return settlement(path, kind, state, fields);
  }

  /// An answered transaction still needs recovery until its index change is recorded.
  private static Optional<PendingOperation> settlement(
      String path, JsonString kind, JsonString state, Map<String, JsonValue> fields)
      throws InvalidReceipt {
    boolean indexed =
        fields.get("index") instanceof JsonObject index
            && index.members().get("after") instanceof JsonString after
            && after.value().matches("sha256:[0-9a-f]{64}");
    boolean pending =
        switch (state.value()) {
          case "prepared" -> true;
          case "done", "rolled_back" -> !indexed;
          case "failed" -> false;
          default ->
              throw new InvalidReceipt(path, Cause.INVALID_MEMBERS, "has an invalid receipt state");
        };
    if (!pending) return Optional.empty();
    return Optional.of(new PendingOperation(kind.value(), path));
  }

  /// Only a converted world can contain receipts with local identities.
  private static boolean identity(
      WorldView layout, Path file, String id, Map<String, JsonValue> fields, long last)
      throws IOException {
    long number = Long.parseLong(id.substring(2));
    if (number <= last) {
      return !fields.containsKey("format")
          && !fields.containsKey("world")
          && !fields.containsKey("assembly")
          && !fields.containsKey("features")
          && !fields.containsKey("claims");
    }
    if (!new JsonInteger(2).equals(fields.get("format"))
        || !new JsonString(layout.world()).equals(fields.get("world"))
        || !(fields.get("assembly") instanceof JsonString assembly)) return false;
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS)) {
      return assembly.value().equals(layout.assembly())
          && !fields.containsKey("features")
          && !fields.containsKey("claims");
    }
    try {
      ElementScope.of(assembly.value());
    } catch (IllegalArgumentException invalid) {
      throw new IOException("Invalid receipt assembly at " + file, invalid);
    }
    if (!fields.containsKey("features") && !fields.containsKey("claims")) return true;
    return checkedClaims(layout, file.resolveSibling("claims.json"), fields);
  }

  /// A historic assembly need not have a live header. Its receipt and fingerprinted evidence must
  /// still identify the same world, assembly and feature set.
  private static boolean checkedClaims(WorldView layout, Path file, Map<String, JsonValue> receipt)
      throws IOException {
    var features =
        new JsonArray(layout.features().stream().<JsonValue>map(JsonString::new).toList());
    if (!features.equals(receipt.get("features")) || !receipt.containsKey("claims")) return false;
    String path = layout.root().relativize(file).toString().replace('\\', '/');
    byte[] bytes;
    try {
      requireRegular(file);
      bytes = HistoryReads.read(file);
    } catch (NoSuchFileException missing) {
      throw new InvalidReceipt(path, Cause.WRONG_FILES, "must match the receipt declaration");
    }
    if (!new JsonString(Fingerprint.of(bytes).text()).equals(receipt.get("claims"))) {
      throw new InvalidReceipt(path, Cause.WRONG_FILES, "wrong fingerprint");
    }
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted(var value))) {
      throw new InvalidReceipt(path, Cause.NOT_CANONICAL, "is not canonical JSON");
    }
    if (!(value instanceof JsonObject object)) {
      throw new InvalidReceipt(path, Cause.INVALID_MEMBERS, "must be a JSON object");
    }
    var claims = object.members();
    if (!new JsonInteger(2).equals(claims.get("format"))
        || !new JsonString(layout.world()).equals(claims.get("world"))
        || !features.equals(claims.get("features"))
        || !Objects.equals(receipt.get("assembly"), claims.get("assembly"))
        || (receipt.containsKey("dimension")
            && !Objects.equals(receipt.get("dimension"), claims.get("dimension")))) {
      throw new InvalidReceipt(path, Cause.INVALID_MEMBERS, "has an invalid claims identity");
    }
    return true;
  }
}
