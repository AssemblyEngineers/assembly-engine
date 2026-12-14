package org.assemblyengine.sync.core;

import java.nio.ByteBuffer;

/// A request as the routes see it, with nothing of the HTTP server that read it.
///
/// @param method the HTTP method
/// @param path the path as sent, not decoded, without the query
/// @param query the query as sent, not decoded, empty when there is none
/// @param authorization the value of the `Authorization` header, empty when the request has none
/// @param body the body, read up to one byte past the largest the mod accepts, empty when the
///   request has none
record Request(String method, String path, String query, String authorization, ByteBuffer body) {
  /// A request with no body.
  Request(String method, String path, String query, String authorization) {
    this(method, path, query, authorization, ByteBuffer.allocate(0));
  }

  /// The body as bytes.
  byte[] bodyBytes() {
    ByteBuffer copy = body.duplicate();
    byte[] bytes = new byte[copy.remaining()];
    copy.get(bytes);
    return bytes;
  }
}
