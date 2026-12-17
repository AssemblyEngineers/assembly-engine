package org.assemblyengine.workspace;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult.Input;

/// Identifies a bound editor snapshot from its captured inputs and open document versions.
final class SnapshotId {
  private static final Comparator<Input> ORDER =
      Comparator.comparing(Input::kind, CodePointOrder.INSTANCE)
          .thenComparing(Input::path, CodePointOrder.INSTANCE);

  private SnapshotId() {}

  /// Hashes the canonical input and version object, independent of input iteration order.
  static String of(List<Input> inputs, Map<String, Integer> versions) {
    List<JsonValue> inputValues = inputs.stream().sorted(ORDER).map(SnapshotId::input).toList();
    var versionValues = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    versions.forEach((path, version) -> versionValues.put(path, new JsonInteger(version)));
    var value =
        new JsonObject(
            Map.of(
                "inputs", new JsonArray(inputValues), "versions", new JsonObject(versionValues)));
    return Fingerprint.of(value).text().substring(7);
  }

  /// Projects a captured digest or its absence into the identity object.
  private static JsonValue input(Input input) {
    JsonValue digest = input.digest().<JsonValue>map(JsonString::new).orElse(JsonNull.NULL);
    return new JsonObject(
        Map.of(
            "kind",
            new JsonString(input.kind()),
            "path",
            new JsonString(input.path()),
            "digest",
            digest));
  }
}
