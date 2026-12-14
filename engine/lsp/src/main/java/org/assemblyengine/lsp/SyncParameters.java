package org.assemblyengine.lsp;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Reads full-text document synchronization notifications without mutating session state.
final class SyncParameters {
  private SyncParameters() {}

  /// An opened or replaced document with a signed 32-bit version.
  record Text(String uri, int version, String text) {}

  /// Reads the required fields of a full document open.
  static Optional<Text> open(JsonValue params) {
    Optional<JsonObject> document = document(params);
    if (document.isEmpty()) {
      return Optional.empty();
    }
    JsonObject item = document.orElseThrow();
    if (!(item.members().get("languageId") instanceof JsonString)
        || !(item.members().get("text") instanceof JsonString text)) {
      return Optional.empty();
    }
    return text(item, text.value());
  }

  /// Reads exactly one full-text replacement, rejecting incremental changes.
  static Optional<Text> change(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("contentChanges") instanceof JsonArray changes)
        || changes.elements().size() != 1
        || !(changes.elements().getFirst() instanceof JsonObject change)
        || change.members().containsKey("range")
        || !(change.members().get("text") instanceof JsonString text)) {
      return Optional.empty();
    }
    return document(params).flatMap(document -> text(document, text.value()));
  }

  /// Reads a save notification's document, validating but not using its optional text.
  static Optional<String> save(JsonValue params) {
    if (!(params instanceof JsonObject object)) {
      return Optional.empty();
    }
    JsonValue text = object.members().get("text");
    if (text != null && !(text instanceof JsonString)) {
      return Optional.empty();
    }
    return uri(params);
  }

  /// Reads the required document URI of a save or close notification.
  static Optional<String> uri(JsonValue params) {
    return document(params)
        .flatMap(document ->
            document.members().get("uri") instanceof JsonString uri
                ? Optional.of(uri.value())
                : Optional.empty());
  }

  /// Reads a versioned document only when all scalar values have the required types.
  private static Optional<Text> text(JsonObject document, String text) {
    if (!(document.members().get("uri") instanceof JsonString uri)
        || !(document.members().get("version") instanceof JsonInteger version)
        || version.value() < Integer.MIN_VALUE
        || version.value() > Integer.MAX_VALUE) {
      return Optional.empty();
    }
    return Optional.of(new Text(uri.value(), (int) version.value(), text));
  }

  /// Extracts a required text document object from notification parameters.
  private static Optional<JsonObject> document(JsonValue params) {
    if (params instanceof JsonObject object
        && object.members().get("textDocument") instanceof JsonObject document) {
      return Optional.of(document);
    }
    return Optional.empty();
  }
}
