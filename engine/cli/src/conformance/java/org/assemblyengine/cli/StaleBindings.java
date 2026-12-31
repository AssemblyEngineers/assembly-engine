package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// These fixtures declare one consumer per solved path. Derive the rows from their premises and the
/// bytes the independent client intends to install.
final class StaleBindings {
  static final String TABLE = ".ae-world/bindings/bay.json";
  private final Map<String, JsonValue> rows = new TreeMap<>();

  static StaleBindings current(Path table) throws IOException {
    var bindings = new StaleBindings();
    if (Files.exists(table)) {
      var read = (ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(table));
      bindings.rows.putAll(((JsonObject) read.value()).members());
    }
    return bindings;
  }

  /// A removed input ceases to have a consumer in the proposed table.
  void omitMissing(Path site) {
    rows.keySet().removeIf(path -> Files.notExists(site.resolve("bay").resolve(path)));
  }

  void bind(String element, String member, byte[] bytes) {
    var pair = new JsonArray(List.of(new JsonString("bay." + element), new JsonString(member)));
    rows.put(
        "data/solved/" + element + "." + member,
        new JsonObject(
            Map.of(
                "file",
                new JsonString(Fingerprint.of(bytes).text()),
                "bindings",
                new JsonArray(List.of(pair)))));
  }

  byte[] bytes() {
    return CanonicalJson.write(new JsonObject(rows));
  }

  void write(Path root) throws IOException {
    if (rows.isEmpty()) return;
    Path table = root.resolve(TABLE);
    Files.createDirectories(table.getParent());
    Files.write(table, bytes());
  }
}
