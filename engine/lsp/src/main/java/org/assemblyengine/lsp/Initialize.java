package org.assemblyengine.lsp;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.lsp.SourcePositions.Encoding;
import org.assemblyengine.workspace.EditorContext;

/// Selects one site and a position encoding from an initialization request.
final class Initialize {
  private Initialize() {}

  /// The site, position encoding and client preferences selected for the session.
  ///
  /// @param site the workspace folder
  /// @param encoding the negotiated position encoding
  /// @param client what the client asked for beyond the standard protocol
  record Selection(Path site, Encoding encoding, Client client) {}

  /// The hover markup the client prefers.
  enum Markup {
    PLAINTEXT,
    MARKDOWN
  }

  /// Whether the client states `textDocument.rename.prepareSupport`, which the protocol requires
  /// before a server may describe its rename support with options.
  enum RenamePreparation {
    STATED,
    UNSTATED
  }

  /// The client's preferences and the context it asks to start with.
  ///
  /// @param context the change the initialization options make to the command line's selection
  /// @param hover the hover markup the client prefers among those the server writes
  /// @param status whether the client asked for `ae/status` notifications
  /// @param fixConfidence whether to include confidence in diagnostic fixes and code actions
  /// @param rename whether the client can ask for a rename to be prepared
  record Client(
      EditorContext.Request context,
      Markup hover,
      EditorWorkspace.StatusNotifications status,
      boolean fixConfidence,
      RenamePreparation rename) {}

  /// Reads the sole workspace folder, or the root URI when folders are absent or null.
  static Optional<Selection> read(JsonValue params) {
    if (!(params instanceof JsonObject object)) {
      return Optional.empty();
    }
    Optional<Path> site = site(object);
    Optional<Encoding> encoding = encoding(object);
    Optional<EditorContext.Request> context = ContextJson.initialization(object);
    if (site.isEmpty() || encoding.isEmpty() || context.isEmpty()) {
      return Optional.empty();
    }
    var client =
        new Client(
            context.orElseThrow(),
            markup(object),
            status(object),
            requested(object, "fixConfidence"),
            preparation(object));
    return Optional.of(new Selection(site.orElseThrow(), encoding.orElseThrow(), client));
  }

  /// The first of Markdown and plain text in the client's preference order for hover, or plain text
  /// when it states none.
  private static Markup markup(JsonObject params) {
    JsonValue formats =
        member(params, "capabilities", "textDocument", "hover", "contentFormat").orElse(null);
    if (formats instanceof JsonArray array) {
      for (JsonValue format : array.elements()) {
        if (format instanceof JsonString text && text.value().equals("markdown")) {
          return Markup.MARKDOWN;
        }
        if (format instanceof JsonString text && text.value().equals("plaintext")) {
          return Markup.PLAINTEXT;
        }
      }
    }
    return Markup.PLAINTEXT;
  }

  /// Whether `capabilities.experimental.ae.status` is true.
  private static EditorWorkspace.StatusNotifications status(JsonObject params) {
    return requested(params, "status")
        ? EditorWorkspace.StatusNotifications.SEND
        : EditorWorkspace.StatusNotifications.OMIT;
  }

  private static boolean requested(JsonObject params, String extension) {
    return member(params, "capabilities", "experimental", "ae", extension).orElse(null)
        == JsonBoolean.TRUE;
  }

  /// Whether `capabilities.textDocument.rename.prepareSupport` is true.
  private static RenamePreparation preparation(JsonObject params) {
    boolean stated =
        member(params, "capabilities", "textDocument", "rename", "prepareSupport").orElse(null)
            == JsonBoolean.TRUE;
    return stated ? RenamePreparation.STATED : RenamePreparation.UNSTATED;
  }

  /// A nested member reached through objects, or empty when any step is absent or not an object.
  private static Optional<JsonValue> member(JsonObject object, String... names) {
    JsonValue current = object;
    for (String name : names) {
      if (!(current instanceof JsonObject step) || !step.members().containsKey(name)) {
        return Optional.empty();
      }
      current = step.members().get(name);
    }
    return Optional.of(current);
  }

  /// Advertises exactly the supported full synchronization and editor methods, with rename in the
  /// form the client can take.
  static JsonObject result(Encoding encoding, RenamePreparation preparation) {
    String name = encoding == Encoding.UTF32 ? "utf-32" : "utf-16";
    JsonValue rename =
        preparation == RenamePreparation.STATED
            ? new JsonObject(Map.of("prepareProvider", JsonBoolean.TRUE))
            : JsonBoolean.TRUE;
    var sync =
        new JsonObject(
            Map.of(
                "openClose",
                JsonBoolean.TRUE,
                "change",
                new JsonInteger(1),
                "save",
                JsonBoolean.TRUE));
    var capabilities =
        new JsonObject(
            Map.ofEntries(
                Map.entry("positionEncoding", new JsonString(name)),
                Map.entry("textDocumentSync", sync),
                Map.entry("completionProvider", new JsonObject(Map.of())),
                Map.entry("hoverProvider", JsonBoolean.TRUE),
                Map.entry("definitionProvider", JsonBoolean.TRUE),
                Map.entry("referencesProvider", JsonBoolean.TRUE),
                Map.entry("renameProvider", rename),
                Map.entry("documentSymbolProvider", JsonBoolean.TRUE),
                Map.entry("documentFormattingProvider", JsonBoolean.TRUE),
                Map.entry(
                    "codeActionProvider",
                    new JsonObject(
                        Map.of(
                            "codeActionKinds",
                            new JsonArray(List.of(new JsonString("quickfix")))))),
                Map.entry("experimental", new JsonObject(Map.of("ae", extensions())))));
    return new JsonObject(Map.of("capabilities", capabilities));
  }

  /// The Assembly Engine protocol extensions this server implements. A client that knows none of
  /// them still gets every standard method.
  private static JsonObject extensions() {
    return new JsonObject(
        Map.of(
            "protocol",
            new JsonInteger(1),
            "context",
            JsonBoolean.TRUE,
            "status",
            JsonBoolean.TRUE,
            "diagnosticDetails",
            JsonBoolean.TRUE,
            "fixConfidence",
            JsonBoolean.TRUE));
  }

  /// Selects the required file URI without falling back from an explicit invalid folder list.
  private static Optional<Path> site(JsonObject params) {
    JsonValue folders = params.members().get("workspaceFolders");
    JsonValue uri;
    if (folders == null || folders instanceof JsonNull) {
      uri = params.members().get("rootUri");
    } else if (folders instanceof JsonArray array
        && array.elements().size() == 1
        && array.elements().getFirst() instanceof JsonObject folder) {
      uri = folder.members().get("uri");
    } else {
      return Optional.empty();
    }
    return uri instanceof JsonString text ? filePath(text.value()) : Optional.empty();
  }

  /// Accepts an absolute local file URI without changing its filesystem traversal.
  static Optional<Path> filePath(String text) {
    try {
      URI uri = new URI(text);
      if (!uri.isAbsolute()
          || !"file".equalsIgnoreCase(uri.getScheme())
          || uri.getRawAuthority() != null) {
        return Optional.empty();
      }
      Path path = Path.of(uri);
      return path.isAbsolute() ? Optional.of(path) : Optional.empty();
    } catch (URISyntaxException | IllegalArgumentException | FileSystemNotFoundException _) {
      return Optional.empty();
    }
  }

  /// Selects UTF-32 when offered, or UTF-16 when the optional capability is absent.
  private static Optional<Encoding> encoding(JsonObject params) {
    JsonValue capabilities = params.members().get("capabilities");
    if (capabilities == null) {
      return Optional.of(Encoding.UTF16);
    }
    if (!(capabilities instanceof JsonObject object)) {
      return Optional.empty();
    }
    JsonValue general = object.members().get("general");
    if (general == null) {
      return Optional.of(Encoding.UTF16);
    }
    if (!(general instanceof JsonObject generalObject)) {
      return Optional.empty();
    }
    JsonValue offered = generalObject.members().get("positionEncodings");
    if (offered == null) {
      return Optional.of(Encoding.UTF16);
    }
    if (!(offered instanceof JsonArray array)) {
      return Optional.empty();
    }
    var names = new ArrayList<String>();
    for (JsonValue value : array.elements()) {
      if (!(value instanceof JsonString name)) {
        return Optional.empty();
      }
      names.add(name.value());
    }
    return Optional.of(Encoding.select(List.copyOf(names)));
  }
}
