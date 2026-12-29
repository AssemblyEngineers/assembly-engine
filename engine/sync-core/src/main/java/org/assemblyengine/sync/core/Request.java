package org.assemblyengine.sync.core;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.sync.protocol.Info;

/// A request as the routes see it, with nothing of the HTTP server that read it.
///
/// @param method the HTTP method
/// @param path the path as sent, not decoded, without the query
/// @param query the query as sent, not decoded, empty when there is none
/// @param authorization the value of the `Authorization` header, empty when the request has none
/// @param body the body, read up to one byte past the largest the mod accepts, empty when the
///   request has none
/// @param protocols all values of the `Assembly-Protocol` header
record Request(
    String method,
    String path,
    String query,
    String authorization,
    ByteBuffer body,
    List<String> protocols) {
  /// A request without a version preference.
  Request(String method, String path, String query, String authorization, ByteBuffer body) {
    this(method, path, query, authorization, body, List.of());
  }

  /// A request with no body.
  Request(String method, String path, String query, String authorization) {
    this(method, path, query, authorization, ByteBuffer.allocate(0));
  }

  /// Only one explicit opt-in enables the inverse extensions.
  Info.Profile profile() {
    return protocols.equals(List.of(Info.PROTOCOL)) ? Info.Profile.CURRENT : Info.Profile.LEGACY;
  }

  boolean validProtocol() {
    return protocols.isEmpty()
        || protocols.equals(List.of(Info.PROTOCOL_WITHOUT_RUNNING_WATER))
        || profile() == Info.Profile.CURRENT;
  }

  /// The body as bytes.
  byte[] bodyBytes() {
    ByteBuffer copy = body.duplicate();
    byte[] bytes = new byte[copy.remaining()];
    copy.get(bytes);
    return bytes;
  }
}
