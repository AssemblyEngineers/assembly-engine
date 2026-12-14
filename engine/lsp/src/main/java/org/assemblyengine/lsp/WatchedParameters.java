package org.assemblyengine.lsp;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Reads a complete watched-file notification before it can invalidate a compile.
final class WatchedParameters {
  private WatchedParameters() {}

  /// Returns raw absolute paths only when every change has a valid URI and LSP change type.
  static Optional<List<Path>> read(JsonValue params) {
    if (!(params instanceof JsonObject object)
        || !(object.members().get("changes") instanceof JsonArray changes)) {
      return Optional.empty();
    }
    var paths = new ArrayList<Path>();
    for (JsonValue value : changes.elements()) {
      if (!(value instanceof JsonObject change)
          || !(change.members().get("uri") instanceof JsonString uri)
          || !(change.members().get("type") instanceof JsonInteger type)
          || type.value() < 1
          || type.value() > 3) {
        return Optional.empty();
      }
      Optional<Path> path = Initialize.filePath(uri.value());
      if (path.isEmpty()) {
        return Optional.empty();
      }
      paths.add(path.orElseThrow());
    }
    return Optional.of(List.copyOf(paths));
  }
}
