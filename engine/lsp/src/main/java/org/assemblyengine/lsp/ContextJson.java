package org.assemblyengine.lsp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.EditorContext.Change;
import org.assemblyengine.workspace.EditorContext.Chosen;
import org.assemblyengine.workspace.EditorContext.Clear;
import org.assemblyengine.workspace.EditorContext.Empty;
import org.assemblyengine.workspace.EditorContext.Keep;
import org.assemblyengine.workspace.EditorContext.Request;
import org.assemblyengine.workspace.EditorContext.Select;
import org.assemblyengine.workspace.EditorContext.Selection;
import org.assemblyengine.workspace.EditorContext.Slot;

/// Reads a context request from the protocol's parameters, and writes a selection as the protocol
/// reports it.
final class ContextJson {
  private ContextJson() {}

  /// The selection as the protocol reports it.
  static JsonObject json(Selection selection) {
    var members = new LinkedHashMap<String, JsonValue>();
    members.put("generation", new JsonInteger(selection.generation()));
    members.put("snapshot", json(selection.snapshot()));
    members.put("registry", json(selection.registry()));
    return new JsonObject(members);
  }

  /// The slot as the protocol reports it: null, or its selector and origin.
  private static JsonValue json(Slot slot) {
    return switch (slot) {
      case Empty _ -> JsonNull.NULL;
      case Chosen chosen ->
          new JsonObject(
              Map.of(
                  "selector",
                  new JsonString(chosen.selector().digits()),
                  "origin",
                  new JsonString(origin(chosen.origin()))));
    };
  }

  /// The protocol's name for where a selection came from.
  private static String origin(EditorContext.Origin origin) {
    return switch (origin) {
      case COMMAND_LINE -> "command_line";
      case INITIALIZATION -> "initialization";
      case CLIENT -> "client";
    };
  }

  /// Reads `{snapshot?, registry?}`, each a digest or prefix, `sha256:` optional, or null. An
  /// unknown member is ignored; a member of another type or a malformed selector refuses the whole
  /// request.
  static Optional<Request> read(JsonValue params) {
    if (!(params instanceof JsonObject object)) {
      return Optional.empty();
    }
    Optional<Change> snapshot = change(object, "snapshot");
    Optional<Change> registry = change(object, "registry");
    if (snapshot.isEmpty() || registry.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Request(snapshot.orElseThrow(), registry.orElseThrow()));
  }

  /// Reads `initializationOptions.ae.context`, which is optional at every level.
  static Optional<Request> initialization(JsonObject params) {
    if (!(params.members().get("initializationOptions") instanceof JsonObject options)
        || !(options.members().get("ae") instanceof JsonObject ae)) {
      return Optional.of(new Request(new Keep(), new Keep()));
    }
    return Optional.ofNullable(ae.members().get("context"))
        .map(ContextJson::read)
        .orElseGet(() -> Optional.of(new Request(new Keep(), new Keep())));
  }

  /// One member's change: absent keeps the input, null clears it, and a selector sets it. Empty
  /// when the member is malformed.
  private static Optional<Change> change(JsonObject object, String name) {
    if (!object.members().containsKey(name)) {
      return Optional.of(new Keep());
    }
    if (object.members().get(name) instanceof JsonString text) {
      return DigestPrefix.parse(text.value()).map(Select::new);
    }
    return object.members().get(name) instanceof JsonNull
        ? Optional.of(new Clear())
        : Optional.empty();
  }
}
