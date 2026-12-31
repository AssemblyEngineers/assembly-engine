package org.assemblyengine.engine.conversion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Stable findings alone belong to the confirmation fingerprint.
final class Findings {
  /// A preview finding has a concrete input path and a repeatable reason.
  private record Issue(String path, String reason) {
    JsonValue json() {
      return new JsonObject(Map.of("path", new JsonString(path), "reason", new JsonString(reason)));
    }
  }

  private final List<Issue> warnings = new ArrayList<>();
  private final List<Issue> refusals = new ArrayList<>();

  void warn(String path, String reason) {
    warnings.add(new Issue(path, reason));
  }

  void refuse(String path, String reason) {
    refusals.add(new Issue(path, reason));
  }

  boolean refused() {
    return !refusals.isEmpty();
  }

  JsonArray warnings() {
    return ordered(warnings);
  }

  JsonArray refusals() {
    return ordered(refusals);
  }

  /// Keep the original order of findings at the same path.
  private static JsonArray ordered(List<Issue> items) {
    return new JsonArray(
        items.stream()
            .distinct()
            .sorted(Comparator.comparing(Issue::path, CodePointOrder.INSTANCE))
            .map(Issue::json)
            .toList());
  }
}
