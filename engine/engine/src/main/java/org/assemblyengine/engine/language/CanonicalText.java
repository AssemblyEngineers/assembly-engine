package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;

/// A file's canonical form, empty when it has no blocks or comments.
public record CanonicalText(String text) {
  /// The canonical form as the UTF-8 bytes a file holds.
  public byte[] bytes() {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
