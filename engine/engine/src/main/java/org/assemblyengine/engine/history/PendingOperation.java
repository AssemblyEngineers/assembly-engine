package org.assemblyengine.engine.history;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.index.IndexReader;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.receipt.ReceiptStore;

/// Reports the first operation requiring settlement without opening a writer or contacting a
/// server.
public record PendingOperation(String operation, String path) {
  /// A recovery journal takes precedence over the receipt it may finish.
  public static Optional<PendingOperation> read(WorldView layout) throws IOException {
    OpenedWorld.requireValidated(layout);
    for (var marker :
        List.of(
            new PendingOperation("publish", PlanPaths.pending(layout)),
            new PendingOperation("index", IndexReader.pending(layout)))) {
      Path file = layout.root().resolve(marker.path());
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
      requireRegular(file);
      return Optional.of(marker);
    }
    Path entries = layout.root().resolve(ReceiptStore.directory(layout));
    if (Files.notExists(entries, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
    if (!Files.isDirectory(entries, LinkOption.NOFOLLOW_LINKS)) {
      throw new IOException("Expected a receipt directory at " + entries);
    }
    try (var files = Files.list(entries)) {
      for (Path directory : files.sorted().toList()) {
        String id = directory.getFileName().toString();
        if (!id.matches("r-[0-9]{12}")
            || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
          throw new IOException("Invalid receipt directory at " + directory);
        }
        Path file = directory.resolve("receipt.json");
        requireRegular(file);
        Optional<PendingOperation> pending = receipt(layout, file, id);
        if (pending.isPresent()) return pending;
      }
    }
    return Optional.empty();
  }

  /// A linked marker or receipt cannot establish a pending operation in this world.
  private static void requireRegular(Path file) throws IOException {
    if (!Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS)
        .isRegularFile()) {
      throw new IOException("Expected a regular file at " + file);
    }
  }

  /// An answered transaction still needs recovery until its index change is recorded.
  private static Optional<PendingOperation> receipt(WorldView layout, Path file, String id)
      throws IOException {
    if (!(CanonicalJson.read(Files.readAllBytes(file)) instanceof ReadResult.Accepted(var value))
        || !(value instanceof JsonObject object)) {
      throw new IOException("Invalid receipt at " + file);
    }
    var fields = object.members();
    if (!new JsonString(id).equals(fields.get("receipt_id"))
        || !(fields.get("kind") instanceof JsonString kind)
        || !List.of("apply", "rollback").contains(kind.value())
        || !(fields.get("state") instanceof JsonString state)
        || !identity(layout, id, fields)) {
      throw new IOException("Invalid receipt identity or state at " + file);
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
          default -> throw new IOException("Invalid receipt state at " + file);
        };
    if (!pending) return Optional.empty();
    return Optional.of(
        new PendingOperation(
            kind.value(), ReceiptStore.directory(layout) + "/" + id + "/receipt.json"));
  }

  /// Only a converted world can contain receipts with local identities.
  private static boolean identity(WorldView layout, String id, Map<String, JsonValue> fields) {
    long number = Long.parseLong(id.substring(2));
    long last = layout.legacyHistory().map(WorldView.LegacyHistory::receipts).orElse(0L);
    if (number <= last) {
      return !fields.containsKey("format")
          && !fields.containsKey("world")
          && !fields.containsKey("assembly");
    }
    return new JsonInteger(2).equals(fields.get("format"))
        && new JsonString(layout.world()).equals(fields.get("world"))
        && new JsonString(layout.assembly()).equals(fields.get("assembly"));
  }
}
