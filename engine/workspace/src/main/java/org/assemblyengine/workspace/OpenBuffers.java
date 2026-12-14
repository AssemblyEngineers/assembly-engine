package org.assemblyengine.workspace;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/// Accepted full-text document overlays and the documents awaiting resynchronization.
public final class OpenBuffers {
  private final Map<String, Buffer> buffers = new LinkedHashMap<>();
  private final Set<String> awaiting = new LinkedHashSet<>();

  /// No buffer is open until the client opens one.
  OpenBuffers() {}

  /// Opens a previously closed path with its initial version and text.
  boolean open(String path, Buffer buffer) {
    if (buffers.containsKey(path)) {
      return false;
    }
    buffers.put(path, buffer);
    return true;
  }

  /// Accepts a full replacement only when its version advances the open document.
  boolean change(String path, Buffer replacement) {
    Buffer previous = buffers.get(path);
    if (previous == null || replacement.version() <= previous.version()) {
      return false;
    }
    buffers.put(path, replacement);
    awaiting.remove(path);
    return true;
  }

  /// Closes an open path, including one whose resynchronizing text was still pending.
  boolean close(String path) {
    if (buffers.remove(path) == null) {
      return false;
    }
    awaiting.remove(path);
    return true;
  }

  /// Requires fresh full text for every buffer open at a parse error.
  void resynchronize() {
    awaiting.clear();
    awaiting.addAll(buffers.keySet());
  }

  /// Requires fresh full text for these open buffers, as an ended workspace that was waiting for
  /// them still did. A path that is not open is passed over.
  void await(Set<String> paths) {
    for (String path : paths) {
      if (buffers.containsKey(path)) {
        awaiting.add(path);
      }
    }
  }

  boolean awaitingResynchronization() {
    return !awaiting.isEmpty();
  }

  /// Captures a stable set of texts and versions for one compile.
  Map<String, Buffer> capture() {
    return Map.copyOf(buffers);
  }

  /// One accepted full text and its signed 32-bit version.
  public record Buffer(int version, String text) {}
}
