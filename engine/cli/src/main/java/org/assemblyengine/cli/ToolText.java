package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.Delivery;

/// The current printable text, independent of the captured data a tool reads.
final class ToolText {
  private ToolText() {}

  /// Effective bytes and the version for an open document, or null for a closed file.
  record Current(EditorResult.Source source, JsonValue version) {}

  /// Reads an accepted buffer first, or the current closed file at a bound source path.
  static Optional<Current> read(Path site, String path, Delivery.Current current)
      throws IOException {
    var open = open(path, current);
    if (open.isPresent()) return open;
    return readClosed(site, path);
  }

  /// A closed document has no editor version.
  static Optional<Current> readClosed(Path site, String path) throws IOException {
    Path relative = Path.of(path);
    if (relative.isAbsolute() || relative.normalize().startsWith("..")) {
      throw new IllegalArgumentException("a bound source path escapes the world");
    }
    try {
      return Optional.of(
          new Current(
              new EditorResult.Source(Files.readAllBytes(site.resolve(relative))), JsonNull.NULL));
    } catch (NoSuchFileException missing) {
      return Optional.empty();
    }
  }

  /// The accepted buffer of a path, when its document is open.
  static Optional<Current> open(String path, Delivery.Current current) {
    return Optional.ofNullable(buffers(current).get(path));
  }

  /// The text of each accepted buffer, by path.
  static Map<String, EditorResult.Source> texts(Delivery.Current current) {
    var texts = new LinkedHashMap<String, EditorResult.Source>();
    buffers(current).forEach((path, buffer) -> texts.put(path, buffer.source()));
    return texts;
  }

  /// The accepted buffers by path, each of which has its text and version.
  static Map<String, Current> buffers(Delivery.Current current) {
    var buffers = new LinkedHashMap<String, Current>();
    for (JsonObject buffer : current.buffers()) {
      if (!(buffer.members().get("path") instanceof JsonString(String name))
          || !(buffer.members().get("text") instanceof JsonString(String text))
          || !(buffer.members().get("version") instanceof JsonInteger(long version))
          || version < Integer.MIN_VALUE
          || version > Integer.MAX_VALUE) {
        throw new IllegalStateException("an accepted buffer is invalid");
      }
      buffers.put(
          name,
          new Current(
              new EditorResult.Source(text.getBytes(StandardCharsets.UTF_8)),
              new JsonInteger(version)));
    }
    return buffers;
  }
}
