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
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;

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

  public static Optional<PendingOperation> readAll(List<? extends WorldView> views)
      throws IOException {
    return read(views, Purpose.INSPECT);
  }

  /// Only writers require a declared imported history to be present.
  private enum Purpose {
    INSPECT,
    WRITE
  }

  /// Inspection can identify a world from its headers alone. Writers require the imported history.
  private static Optional<PendingOperation> read(List<? extends WorldView> views, Purpose purpose)
      throws IOException {
    var layout = views.getFirst();
    for (var view : views) {
      OpenedWorld.requireValidated(view);
      if (!view.root().equals(layout.root())
          || !view.world().equals(layout.world())
          || !view.features().equals(layout.features())) {
        throw new IllegalArgumentException("Expected assemblies of one world.");
      }
    }
    var assemblies = views.stream().map(WorldView::assembly).map(JsonString::new).toList();
    long imported =
        views.stream()
            .flatMap(view -> view.legacyHistory().stream())
            .mapToLong(WorldView.LegacyHistory::receipts)
            .max()
            .orElse(0L);


    for (var marker :
        List.of(
            new PendingOperation("publish", PlanPaths.pending(layout)),
            new PendingOperation("index", IndexReader.pending(layout)))) {
      Path file = layout.root().resolve(marker.path());
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
      requireRegular(file);
      return Optional.of(marker);
    }
    String base = ReceiptStore.directory(layout);
    Path entries = layout.root().resolve(base);
    if (Files.notExists(entries, LinkOption.NOFOLLOW_LINKS)) {
      if (purpose == Purpose.WRITE) checkImported(base, 0, imported);
      return Optional.empty();
    }
    if (!Files.readAttributes(entries, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isDirectory()) {
      throw new IOException("Expected a receipt directory at " + entries);
    }
    int count = 0;
    try (var files = Files.list(entries)) {
      for (Path directory : files.sorted().toList()) {
        String id = directory.getFileName().toString();
        if (!ReceiptStore.isReceiptId(id)
            || !Files.readAttributes(
                    directory, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
                .isDirectory()) {
          throw new IOException("Invalid receipt directory at " + directory);
        }
        String expected = ReceiptStore.idOf(++count);
        if (!id.equals(expected)) {
          throw new InvalidReceipt(base + "/" + id, Cause.MISNAMED, "is not the id " + expected);
        }
        Optional<PendingOperation> pending = receipt(layout, base + "/" + id + "/receipt.json", id, assemblies, imported);

        if (pending.isPresent()) return pending;
      }
    }
    checkImported(base, count, imported);
    return Optional.empty();
  }

  /// The conversion record also detects a missing final entry with no later ID to expose the gap.
  private static void checkImported(String base, int count, long imported) throws InvalidReceipt {
    if (count < imported) {
      throw new InvalidReceipt(
          base + "/" + ReceiptStore.idOf(count + 1), Cause.WRONG_FILES, "is missing");
    }
  }

  /// A linked marker or receipt cannot establish a pending operation in this world.
  private static void requireRegular(Path file) throws IOException {
    if (!Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isRegularFile()) {
      throw new IOException("Expected a regular file at " + file);
    }
  }

  /// An answered transaction still needs recovery until its index change is recorded.
  private static Optional<PendingOperation> receipt(
      WorldView layout, String path, String id, List<JsonString> assemblies, long last)
      throws IOException {
    Path file = layout.root().resolve(path);
    byte[] bytes;
    try {
      requireRegular(file);
      bytes = Files.readAllBytes(file);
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
        || !identity(layout, id, fields, assemblies, last)) {
      throw new InvalidReceipt(
          path, Cause.INVALID_MEMBERS, "has an invalid receipt identity or state");

    }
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
      WorldView layout,
      String id,
      Map<String, JsonValue> fields,
      List<JsonString> assemblies,
      long last) {
    long number = Long.parseLong(id.substring(2));
    if (number <= last) {
      return !fields.containsKey("format")
          && !fields.containsKey("world")
          && !fields.containsKey("assembly");
    }
    return new JsonInteger(2).equals(fields.get("format"))
        && new JsonString(layout.world()).equals(fields.get("world"))
        && assemblies.contains(fields.get("assembly"));
  }
}
