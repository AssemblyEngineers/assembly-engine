package org.assemblyengine.engine.sync;

/// What a sync mod answered to a request: the HTTP status and the body exactly as sent. It is the
/// only shape of an answer that leaves the sync package, so no caller sees the HTTP client's types.
/// A class rather than a record, since the body is an array that a record should not hold.
public final class SyncAnswer {
  private final int statusCode;
  private final byte[] body;

  /// Takes ownership of the body, which the caller must not change afterwards.
  public SyncAnswer(int statusCode, byte[] body) {
    this.statusCode = statusCode;
    this.body = body;
  }

  /// The HTTP status code of the answer.
  public int statusCode() {
    return statusCode;
  }

  /// The body as the server sent it, which no reader has checked yet and no one may change.
  public byte[] body() {
    return body;
  }
}
