package org.assemblyengine.serve;

import java.util.Optional;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// A client's request or notification, relayed byte for byte.
final class Relayed implements Entry {
  private static final String MOVE = "ae/tool/move";

  private final byte[] body;
  // The request's id, or null for a notification.
  private final @Nullable JsonValue id;
  private final String method;
  private final Params params;

  /// A message with its body, its id when it is a request, its method and its parameters.
  private Relayed(byte[] body, @Nullable JsonValue id, String method, Params params) {
    this.body = body;
    this.id = id;
    this.method = method;
    this.params = params;
  }

  /// A request and its body.
  static Relayed request(byte[] body, ClientProtocol.Request request) {
    return new Relayed(body, request.id(), request.method(), new Params(request.params()));
  }

  /// A notification and its body.
  static Relayed notification(byte[] body, ClientProtocol.Notification notification) {
    return new Relayed(body, null, notification.method(), new Params(notification.params()));
  }

  @Override
  public Optional<JsonValue> request() {
    return Optional.ofNullable(id);
  }

  String method() {
    return method;
  }

  /// The session a request names, when it gives a string.
  Optional<String> session() {
    return params
        .member("session")
        .filter(JsonString.class::isInstance)
        .map(JsonString.class::cast)
        .map(JsonString::value);
  }

  /// The key a newer message takes this one's place by: for a move of a tool session's handle, its
  /// session, handle and index. Other messages have none.
  Optional<String> key() {
    if (id != null || !method.equals(MOVE)) {
      return Optional.empty();
    }
    return Optional.of(
        params.text("session") + "/" + params.text("handle") + "/" + params.text("index"));
  }

  /// Whether this request separates moves of the same session so an intervening handle or gesture
  /// change sees the move that preceded it.
  boolean barrierFor(Relayed move) {
    return id != null
        && params.member("session").isPresent()
        && params.text("session").equals(move.params.text("session"));
  }

  @Override
  public long size() {
    return body.length;
  }

  @Override
  public Outbound outbound() {
    return new Outbound.Message(body);
  }
}
