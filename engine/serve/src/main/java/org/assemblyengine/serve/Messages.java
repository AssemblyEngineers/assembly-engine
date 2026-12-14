package org.assemblyengine.serve;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// The JSON-RPC messages `ae serve` writes itself, and the parts of a message it reads to route
/// one.
final class Messages {
  private Messages() {}

  /// A response with a result.
  static JsonObject result(JsonValue id, JsonValue result) {
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "result", result));
  }

  /// An error response with no data.
  static JsonObject error(JsonValue id, int code, String message) {
    var error =
        new JsonObject(Map.of("code", new JsonInteger(code), "message", new JsonString(message)));
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "error", error));
  }

  /// An error response whose data names what the client can change.
  static JsonObject error(JsonValue id, int code, String message, JsonObject data) {
    var error =
        new JsonObject(
            Map.of(
                "code", new JsonInteger(code), "message", new JsonString(message), "data", data));
    return new JsonObject(Map.of("jsonrpc", new JsonString("2.0"), "id", id, "error", error));
  }

  /// A notification with its parameters.
  static JsonObject notification(String method, JsonObject params) {
    return new JsonObject(
        Map.of(
            "jsonrpc", new JsonString("2.0"), "method", new JsonString(method), "params", params));
  }

  /// A notification without parameters.
  static JsonObject notification(String method) {
    return new JsonObject(
        Map.of("jsonrpc", new JsonString("2.0"), "method", new JsonString(method)));
  }

  /// The bytes the front writes for a message.
  static byte[] bytes(JsonObject message) {
    return CanonicalJson.write(message);
  }

  /// A message a child sent, as far as the front reads it: a response with its id, or a
  /// notification with its method and parameters.
  sealed interface Sent permits Response, Notice {}

  /// A response to the request with this id, with a result or an error.
  record Response(JsonValue id, Answer answer, JsonValue content) implements Sent {}

  /// Whether a response holds a result or an error.
  enum Answer {
    RESULT,
    ERROR
  }

  /// A notification.
  record Notice(String method, Params params) implements Sent {}

  /// Reads what a child sent. A child writes only responses and notifications, so anything else is
  /// a failure of the child.
  static Optional<Sent> sent(byte[] body) {
    if (!(CanonicalJson.readValue(body) instanceof ReadResult.Accepted(JsonObject message))) {
      return Optional.empty();
    }
    Map<String, JsonValue> members = message.members();
    if (members.containsKey("id")
        && (members.containsKey("result") || members.containsKey("error"))) {
      Answer answer = members.containsKey("error") ? Answer.ERROR : Answer.RESULT;
      return Optional.of(
          new Response(
              members.get("id"),
              answer,
              Objects.requireNonNull(members.get(answer == Answer.RESULT ? "result" : "error"))));
    }
    if (members.get("method") instanceof JsonString(String method)) {
      var params = new Params(Optional.ofNullable(members.get("params")));
      return Optional.of(new Notice(method, params));
    }
    return Optional.empty();
  }
}
