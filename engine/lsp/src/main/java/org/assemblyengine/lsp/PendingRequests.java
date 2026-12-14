package org.assemblyengine.lsp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// Tracks unanswered request ids so completion and cancellation cannot both respond.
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

  /// Completes an unanswered request, ignoring an id already cancelled or completed.
  void complete(JsonValue id, JsonValue result) {
    take(id).ifPresent(response -> response.complete(JsonRpc.result(id, result)));
  }

  /// Fails an unanswered request, ignoring an id already cancelled or completed.
  void fail(JsonValue id, int code, String message) {
    fail(id, JsonRpc.error(id, code, message));
  }

  /// Answers an unanswered request with a prepared error response.
  void fail(JsonValue id, JsonObject error) {
    take(id).ifPresent(response -> response.complete(error));
  }

  /// Cancels only the request's response, leaving a shared compile available to other requests.
  void cancel(JsonValue id) {
    fail(id, -32800, "Request cancelled");
  }

  private synchronized Optional<CompletableFuture<JsonObject>> take(JsonValue id) {
    return Optional.ofNullable(requests.remove(id));
  }
}
