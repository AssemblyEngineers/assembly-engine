package org.assemblyengine.lsp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// Arbitrates settlement of unanswered requests. A wire id may be reused after settlement, so
/// asynchronous work must claim the response future allocated when it registered.
final class PendingRequests {
  private final Map<JsonValue, CompletableFuture<JsonObject>> requests = new LinkedHashMap<>();

  /// Registers an id once and returns the future response for the output writer.
  synchronized Optional<CompletableFuture<JsonObject>> register(JsonValue id) {
    if (requests.containsKey(id)) {
      return Optional.empty();
    }
    var response = new CompletableFuture<JsonObject>();
    requests.put(id, response);
    return Optional.of(response);
  }

  /// Claims only this registration, leaving any newer use of its wire id pending.
  synchronized boolean claim(JsonValue id, CompletableFuture<JsonObject> response) {
    return requests.remove(id, response);
  }

  /// Discards unanswered registrations when the session ends.
  synchronized void clear() {
    requests.clear();
  }

  /// Completes the current registration for a wire id on the reader.
  void complete(JsonValue id, JsonValue result) {
    take(id).ifPresent(response -> response.complete(JsonRpc.result(id, result)));
  }

  /// Fails the current registration for a wire id on the reader.
  void fail(JsonValue id, int code, String message) {
    fail(id, JsonRpc.error(id, code, message));
  }

  /// Answers the current registration with a wire error prepared on the reader.
  void fail(JsonValue id, JsonObject error) {
    take(id).ifPresent(response -> response.complete(error));
  }

  /// Cancels only the request's response, leaving a shared compile available to other requests.
  void cancel(JsonValue id) {
    fail(id, -32800, "Request cancelled");
  }

  /// Releases the registry before completing the future, which may write to the channel.
  private synchronized Optional<CompletableFuture<JsonObject>> take(JsonValue id) {
    return Optional.ofNullable(requests.remove(id));
  }
}
