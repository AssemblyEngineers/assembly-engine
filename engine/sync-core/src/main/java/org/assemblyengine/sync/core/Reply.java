package org.assemblyengine.sync.core;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

/// An answer as the routes give it: a status and a body of canonical JSON, which is UTF-8 text, so
/// it is held as text and an array never has to be copied or compared; or a status and the lines of
/// a stream, which are made one at a time as the connection takes them and never held whole.
///
/// @param status the HTTP status
/// @param body the canonical JSON body, empty for a stream
/// @param stream the lines of a stream answer, or none for an answer with a body
record Reply(int status, String body, Optional<FrameSource> stream) {
  /// An answer with a body.
  Reply(int status, String body) {
    this(status, body, Optional.empty());
  }

  /// A 200 answer with the canonical bytes of a wire model.
  static Reply ok(byte[] canonicalJson) {
    return new Reply(200, new String(canonicalJson, StandardCharsets.UTF_8));
  }

  /// A 202 answer with the canonical bytes of a wire model.
  static Reply accepted(byte[] canonicalJson) {
    return new Reply(202, new String(canonicalJson, StandardCharsets.UTF_8));
  }

  /// A 200 answer whose body is the lines the source makes.
  static Reply streamed(FrameSource lines) {
    return new Reply(200, "", Optional.of(lines));
  }

  /// The body as the bytes to send.
  byte[] bytes() {
    return body.getBytes(StandardCharsets.UTF_8);
  }
}
