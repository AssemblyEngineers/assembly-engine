package org.assemblyengine.lsp;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;

/// Arbitrates settlement of unanswered requests. A wire id may be reused after settlement, so
/// asynchronous work must claim the exact registration allocated before it started.
final class PendingRequests {
  private final Map<JsonValue, Registration> requests = new LinkedHashMap<>();

  /// The reader alone attaches or cancels private work. Shared operations attach no action.
  static final class Registration {
    private final CompletableFuture<JsonObject> response = new CompletableFuture<>();
    private Runnable cancelWork = () -> {};

    CompletableFuture<JsonObject> response() {
      return response;
    }

    void onCancel(Runnable cancelWork) {
      this.cancelWork = cancelWork;
    }

    void cancelWork() {
      cancelWork.run();
    }
  }

  /// Registers an id once, before the reader dispatches its work.
  synchronized Optional<Registration> register(JsonValue id) {
    if (requests.containsKey(id)) {
      return Optional.empty();
    }
    var registration = new Registration();
    requests.put(id, registration);
    return Optional.of(registration);
  }

  /// Claims only this registration, leaving any newer use of its wire id pending.
  synchronized boolean claim(JsonValue id, Registration registration) {
    return requests.remove(id, registration);
  }

  /// Discards unanswered registrations when the session ends.
  synchronized void clear() {
    requests.clear();
  }

  /// Completes the current registration for a wire id on the reader.
  void complete(JsonValue id, JsonValue result) {
    take(id)
        .ifPresent(registration -> registration.response().complete(JsonRpc.result(id, result)));
  }

  /// Fails the current registration for a wire id on the reader.
  void fail(JsonValue id, int code, String message) {
    fail(id, JsonRpc.error(id, code, message));
  }

  /// Answers the current registration with a wire error prepared on the reader.
  void fail(JsonValue id, JsonObject error) {
    take(id).ifPresent(registration -> registration.response().complete(error));
  }

  /// Claims the reply before interrupting work that belongs only to this registration.
  void cancel(JsonValue id) {
    take(id)
        .ifPresent(registration -> {
          registration.cancelWork();
          registration.response().complete(JsonRpc.error(id, -32800, "Request cancelled"));
        });
  }

  /// Releases the registry before completing the future, which may write to the channel.
  private synchronized Optional<Registration> take(JsonValue id) {
    return Optional.ofNullable(requests.remove(id));
  }
}
