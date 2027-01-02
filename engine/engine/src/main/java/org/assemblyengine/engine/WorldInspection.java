package org.assemblyengine.engine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.history.PendingOperation;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.extension.api.space.Position;

/// The single read before Studio starts a session. This never opens a worker or runs recovery.
public final class WorldInspection {
  private static final JsonArray EMPTY = new JsonArray(List.of());
  private static final JsonArray FORMATS = new JsonArray(List.of(new JsonInteger(2)));
  private static final String ORIGINAL = "site.ae";

  private WorldInspection() {}

  /// Returns a verdict even for an unrelated or unreadable directory.
  public static JsonObject inspect(Path directory) {
    try {
      Path root = OpenedWorld.checkedDirectory(directory);
      if (OpenedWorld.activationPending(root)) return activation();
      try {
        OpenedWorld.checkConversionFence(root);
      } catch (WorldView.Invalid interrupted) {
        return interrupted(root, interrupted.path());
      }
      if (Files.notExists(root.resolve(OpenedWorld.WORLD), LinkOption.NOFOLLOW_LINKS)
          && Files.isRegularFile(root.resolve(ORIGINAL), LinkOption.NOFOLLOW_LINKS)) {
        return original(root);
      }
      return opened(OpenedWorld.readAll(root));

    } catch (PendingOperation.InvalidReceipt invalid) {
      return invalid(invalid.path(), invalid.reason());

    } catch (WorldView.Invalid invalid) {
      if (invalid.path().equals(OpenedWorld.ACTIVATION)) return activation();
      return invalid(invalid.path(), Objects.requireNonNull(invalid.getMessage()));
    } catch (IOException failure) {
      return invalid(".", "Could not read the world directory.");
    }
  }

  /// The verdict on the world around a folder.
  ///
  /// @param above the folder of the world, if it is not the folder that was asked about
  public record Enclosing(JsonObject verdict, Optional<Path> above) {}

  /// Returns the verdict on the world around a folder, or empty when neither the folder nor one
  /// above it holds a world. An interrupted conversion can leave no header, so the folder itself is
  /// still checked for one.
  public static Optional<Enclosing> inspectEnclosing(Path directory) {
    Optional<Path> root;
    try {
      root = OpenedWorld.enclosingRoot(directory);
    } catch (IOException _) {
      // The folder cannot be read or is no plain directory, and its own verdict says so.
      return Optional.of(new Enclosing(inspect(directory), Optional.empty()));
    }
    var verdict = inspect(root.orElse(directory));
    if (root.isEmpty() && new JsonString("invalid").equals(verdict.members().get("kind"))) {
      return Optional.empty();
    }
    var above = root.filter(found -> !found.equals(directory.toAbsolutePath()));
    return Optional.of(new Enclosing(verdict, above));
  }

  /// A convertible verdict identifies the original header. Preview checks the rest of the input.
  private static JsonObject original(Path root) throws IOException {
    WorldLayout.checkOriginal(root);
    try {
      String name = Headers.originalName(ORIGINAL, Files.readAllBytes(root.resolve(ORIGINAL)));
      return result(
          "convertible",
          ORIGINAL,
          new JsonString(name),
          EMPTY,
          new JsonString(OpenedWorld.CONVERSION_MESSAGE),
          JsonNull.NULL,
          JsonNull.NULL);
    } catch (IllegalArgumentException invalid) {
      return invalid(ORIGINAL, Objects.requireNonNull(invalid.getMessage()));
    }
  }

  /// The partial headers cannot establish an identity until the recorded activation is complete.
  private static JsonObject activation() {
    return result(
        "interrupted",
        OpenedWorld.ACTIVATION,
        JsonNull.NULL,
        EMPTY,
        new JsonString("Interrupted activation."),
        new JsonString("activation"),
        new JsonString("ae world settle"));
  }

  /// The journal's direction is descriptive. Only recovery may act on its contents.
  private static JsonObject interrupted(Path root, String path) throws IOException {
    JsonValue operation = JsonNull.NULL;
    Path staging = OpenedWorld.staging(root);
    Path journal = staging.resolve("journal.json");
    if (Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)
        && Files.isRegularFile(journal, LinkOption.NOFOLLOW_LINKS)
        && CanonicalJson.read(Files.readAllBytes(journal)) instanceof ReadResult.Accepted accepted
        && accepted.value() instanceof JsonObject object
        && object.members().get("direction") instanceof JsonString direction
        && List.of("convert", "undo").contains(direction.value())) {
      operation = direction;
    }
    return result(
        "interrupted",
        path,
        JsonNull.NULL,
        EMPTY,
        new JsonString("Interrupted world operation."),
        operation,
        new JsonString("ae world recover"));
  }

  /// Each assembly supplies its own dimension and bounds.
  private static JsonObject assembly(WorldView layout) {
    var bounds =
        new JsonObject(
            Map.of("min", position(layout.bounds().min()), "max", position(layout.bounds().max())));
    return new JsonObject(
        Map.of(
            "name",
            new JsonString(layout.assembly()),
            "dimension",
            new JsonString(layout.dimension()),
            "bounds",
            bounds));
  }

  /// Report the shared receipt sequence without choosing an assembly for the client.
  private static JsonObject opened(List<OpenedWorld> views) throws IOException {
    var layout = views.getFirst();
    var pending = PendingOperation.readAll(views);
    boolean readOnly = layout.features().contains(WorldFormat.SHARED_CLAIMS);
    return result(
        "world",
        pending.map(PendingOperation::path).orElse(OpenedWorld.WORLD),
        new JsonString(layout.world()),
        new JsonArray(views.stream().<JsonValue>map(WorldInspection::assembly).toList()),
        new JsonArray(layout.features().stream().<JsonValue>map(JsonString::new).toList()),
        readOnly ? new JsonString(OpenedWorld.READ_ONLY) : JsonNull.NULL,
        pending
            .<JsonValue>map(operation -> new JsonString(operation.operation()))
            .orElse(JsonNull.NULL),
        pending.isPresent() ? new JsonString("ae world settle") : JsonNull.NULL);
  }

  /// Coordinates use the language's x, y, z order.
  private static JsonArray position(Position point) {
    return new JsonArray(
        List.of(
            new JsonInteger(point.x()), new JsonInteger(point.y()), new JsonInteger(point.z())));
  }

  /// An invalid root cannot offer an assembly for editing.
  private static JsonObject invalid(String path, String reason) {
    return result(
        "invalid",
        path,
        JsonNull.NULL,
        EMPTY,
        new JsonString(reason),
        JsonNull.NULL,
        JsonNull.NULL);
  }

  /// The handshake keeps unknown identities and absent operations explicit.
  private static JsonObject result(
      String kind,
      String path,
      JsonValue world,
      JsonArray assemblies,
      JsonValue reason,
      JsonValue operation,
      JsonValue settlement) {
    return result(kind, path, world, assemblies, EMPTY, reason, operation, settlement);
  }

  /// Advertise only the features required for this world so older clients can open ordinary worlds.
  private static JsonObject result(
      String kind,
      String path,
      JsonValue world,
      JsonArray assemblies,
      JsonArray features,
      JsonValue reason,
      JsonValue operation,
      JsonValue settlement) {
    return new JsonObject(
        Map.of(
            "kind",
            new JsonString(kind),
            "path",
            new JsonString(path),
            "world",
            world,
            "assemblies",
            assemblies,
            "engine",
            new JsonObject(
                Map.of(
                    "read",
                    FORMATS,
                    "write",
                    features.elements().contains(new JsonString(WorldFormat.SHARED_CLAIMS))
                        ? EMPTY
                        : FORMATS,
                    "features",
                    features)),
            "features",
            features,
            "reason",
            reason,
            "operation",
            operation,
            "settlement",
            settlement));
  }
}
