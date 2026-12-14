package org.assemblyengine.lsp;

import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Reads request envelopes and constructs canonical JSON-RPC messages.
final class JsonRpc {
  private JsonRpc() {}

  /// A request, notification or malformed JSON-RPC envelope.
  sealed interface Incoming permits Request, Notification, Invalid {}

  /// A request whose id must be echoed in its response.
  record Request(JsonValue id, String method, Optional<JsonValue> params) implements Incoming {}

  /// A notification never receives a response.
  record Notification(String method, Optional<JsonValue> params) implements Incoming {}

  /// An envelope that cannot be dispatched.
  record Invalid() implements Incoming {}

  /// Reads the JSON-RPC envelope while ignoring unknown object members.
  static Incoming read(JsonValue value) {
    if (!(value instanceof JsonObject object)
        || !(object.members().get("jsonrpc") instanceof JsonString version)
        || !version.value().equals("2.0")
        || !(object.members().get("method") instanceof JsonString method)) {
      return new Invalid();
    }
    JsonValue id = object.members().get("id");
    var params = Optional.ofNullable(object.members().get("params"));
    if (id == null) {
      return new Notification(method.value(), params);
    }
    if (id instanceof JsonString || id instanceof JsonInteger || id instanceof JsonNull) {
      return new Request(id, method.value(), params);
    }
    return new Invalid();
  }

  /// A successful response, including a JSON null result when appropriate.
  static JsonObject result(JsonValue id, JsonValue result) {
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "result", result));
  }

  /// An error response with its exact protocol code and message.
  static JsonObject error(JsonValue id, int code, String message) {
    var error =
        new JsonObject(Map.of("code", new JsonInteger(code), "message", new JsonString(message)));
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "error", error));
  }

  /// An error response with its code, message and structured data.
  static JsonObject error(JsonValue id, int code, String message, JsonValue data) {
    var error =
        new JsonObject(
            Map.of(
                "code", new JsonInteger(code), "message", new JsonString(message), "data", data));
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "error", error));
  }

  /// A notification with no parameters.
  static JsonObject notification(String method) {
    return new JsonObject(
        Map.of("jsonrpc", new JsonString("2.0"), "method", new JsonString(method)));
  }

  /// A notification carrying its method parameters.
  static JsonObject notification(String method, JsonValue params) {
    return new JsonObject(
        Map.of(
            "jsonrpc", new JsonString("2.0"), "method", new JsonString(method), "params", params));
  }
}
