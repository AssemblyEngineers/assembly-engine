package org.assemblyengine.serve;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// Owns the client id from admission to reply, cancellation or stop. The router uses this only
/// under its monitor, alongside queue changes. Requests of each role are handed out in admission
/// order, even when some of them wait for compile changes first.
///
/// Child replies carry the wire id. A child is responsible for settling its own asynchronous work
/// against the occurrence it received, especially if a cancellation already answered that id.
final class RoutedRequests {
  /// An occurrence of a client id. Timers can hold it without retaining the request body.
  static final class Request {
    private final JsonValue id;
    private final Launcher.Role role;
    private final String method;
    private @Nullable Child child;
    private boolean calling;

    /// Even the same id, destination and method can have successive occurrences.
    private Request(JsonValue id, Launcher.Role role, String method) {
      this.id = id;
      this.role = role;
      this.method = method;
    }

    JsonValue id() {
      return id;
    }

    Launcher.Role role() {
      return role;
    }

    String method() {
      return method;
    }

    boolean taken() {
      return child != null;
    }

    boolean takenBy(Child child) {
      return this.child == child;
    }
  }

  private final LinkedHashMap<JsonValue, Request> pending = new LinkedHashMap<>();
  private final LinkedHashSet<Request> starts = new LinkedHashSet<>();

  /// Reserves the id before any copy can enter a destination queue.
  boolean admit(Relayed message, Launcher.Role role) {
    Optional<JsonValue> id = message.request();
    if (id.isEmpty()) return true;
    var request = new Request(id.orElseThrow(), role, message.method());
    if (pending.putIfAbsent(request.id(), request) != null) return false;
    if (request.method().equals("ae/job/start")) starts.add(request);
    return true;
  }

  /// Finds the occurrence a client cancel names, including one held ahead of a queue.
  @Nullable Request find(JsonValue id) {
    return pending.get(id);
  }

  /// Only the child handed a request can answer its id.
  @Nullable Request taken(Child child, JsonValue id) {
    Request request = pending.get(id);
    return request != null && request.takenBy(child) ? request : null;
  }

  /// Transfers reply ownership when the request leaves the queue.
  Request hand(JsonValue id, Launcher.Role role, Child child) {
    Request request = pending.get(id);
    if (request == null || request.role() != role || request.taken()) {
      throw new IllegalStateException("handing a request outside its queue");
    }
    request.child = child;
    return request;
  }

  /// The tool deadline is armed once per occurrence and only after dispatch.
  @Nullable Request beginToolCall(Child child, JsonValue id) {
    Request request = taken(child, id);
    if (request == null || request.calling || !request.method().startsWith("ae/tool/")) {
      return null;
    }
    request.calling = true;
    return request;
  }

  boolean hasTaken(Child child) {
    return pending.values().stream().anyMatch(request -> request.takenBy(child));
  }

  Optional<JsonValue> firstStart() {
    return starts.isEmpty() ? Optional.empty() : Optional.of(starts.getFirst().id());
  }

  /// Releases the occurrence and the start barrier together, even if its id will be reused.
  void complete(Request request) {
    if (!pending.remove(request.id(), request)) {
      throw new IllegalStateException("completing a request outside its lifetime");
    }
    release(request);
  }

  /// Stops taken requests first, then requests waiting to be handed, including the one that
  /// overflowed. Both groups retain their order for this role.
  List<JsonValue> stop(Launcher.Role role) {
    var taken = new ArrayList<JsonValue>();
    var waiting = new ArrayList<JsonValue>();
    var iterator = pending.values().iterator();
    while (iterator.hasNext()) {
      Request request = iterator.next();
      if (request.role() == role) {
        (request.taken() ? taken : waiting).add(request.id());
        iterator.remove();
        release(request);
      }
    }
    taken.addAll(waiting);
    return taken;
  }

  void clear() {
    pending.values().forEach(this::release);
    pending.clear();
  }

  private void release(Request request) {
    request.child = null;
    starts.remove(request);
  }
}
