package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.conversion.Conversion;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.FileDurability;
import tools.jackson.databind.ObjectMapper;

/// Adapts the original plan-directory cases without changing their stored inputs or golden bytes.
/// Only the typed element names, their dependent fingerprints and the new manifest identity change.
final class WorldPlanCases {
  // These disposable copies exercise planning and history, not crash recovery.
  private static final FileDurability DISPOSABLE = (_, _) -> {};

  private WorldPlanCases() {}

  /// Use the same checked conversion as a user, on a disposable copy of the original inputs.
  static void convert(Path work) throws IOException {
    var preview = Conversion.preview(work, "bay");
    var fingerprint = (JsonString) preview.members().get("fingerprint");
    Conversion.convert(work, "bay", fingerprint.value(), DISPOSABLE);
  }

  /// Build expectations from the original bytes before looking at any output from the planner.
  static String expectedId(WorldLayout layout, Map<String, byte[]> original) throws IOException {
    var gold = plan(original, ".ae/plans/");
    var manifest = object(gold.remove("manifest.json"));
    return PlanReader.idOf(identity(layout, manifest, project(gold)));
  }

  /// Project the protected owner fields, preserving all physical plan evidence.
  private static Map<String, byte[]> project(Map<String, byte[]> gold) {
    var files = new TreeMap<String, byte[]>();
    gold.forEach(
        (name, bytes) -> files.put(name, name.startsWith("cells/") ? cells(bytes) : bytes));
    return files;
  }

  /// Compare the world directory with the complete projected expectation.
  static void check(WorldLayout layout, Map<String, byte[]> original, Map<String, byte[]> actual)
      throws IOException {
    var gold = plan(original, ".ae/plans/");
    var manifest = object(gold.remove("manifest.json"));
    var files = project(gold);
    var identity = identity(layout, manifest, files);
    String id = PlanReader.idOf(identity);
    var found = plan(actual, ".ae-world/plans/");
    var format = SolveConformanceTest.schema("world-format.schema.json");
    var errors = format.validate(new ObjectMapper().readTree(actual.get(".ae-world/format.json")));
    assertTrue(errors.isEmpty(), errors::toString);
    validatePlan(found);
    assertEquals(
        id, ((JsonString) object(found.get("manifest.json")).members().get("plan_id")).value());
    var expected = new LinkedHashMap<>(identity);
    expected.put("plan_id", new JsonString(id));
    expected.put("info", manifest.members().get("info"));
    var encoded = CanonicalJson.write(new JsonObject(expected));
    assertEquals(omitBuild(encoded), omitBuild(found.remove("manifest.json")));
    CaseFiles.assertSameFiles(files, found);
    assertArrayEquals(
        original.get(".ae/protections.json"), actual.get(".ae-world/protections.json"));
    assertInstanceOf(Reading.Accepted.class, PlanReader.read(layout, id));
  }

  /// Validate the published bytes before removing the manifest or normalizing the build ID.
  private static void validatePlan(Map<String, byte[]> plan) throws IOException {
    var json = new ObjectMapper();
    var manifest = SolveConformanceTest.schema("plan-manifest.schema.json");
    var cells = SolveConformanceTest.schema("plan-cells.schema.json");
    var downgrades = SolveConformanceTest.schema("plan-downgrades.schema.json");
    for (var file : plan.entrySet()) {
      String name = file.getKey();
      var schema =
          switch (name) {
            case "manifest.json" -> manifest;
            case "downgrades.json" -> downgrades;
            default -> name.startsWith("cells/") ? cells : null;
          };
      if (schema == null) continue;
      var errors = schema.validate(json.readTree(file.getValue()));
      assertTrue(errors.isEmpty(), () -> name + " " + errors);
    }
  }

  /// One directory, with no derived renders or scene data in the hashed files.
  private static Map<String, byte[]> plan(Map<String, byte[]> files, String prefix) {
    var plans = new TreeMap<String, byte[]>();
    var roots = new java.util.TreeSet<String>();
    files.forEach((path, bytes) -> {
      if (!path.startsWith(prefix)) return;
      int separator = path.indexOf('/', prefix.length());
      String name = path.substring(separator + 1);
      if (name.startsWith("ir/") || name.startsWith("renders/")) return;
      roots.add(path.substring(0, separator));
      plans.put(name, bytes);
    });
    assertEquals(1, roots.size(), "one published plan");
    assertTrue(plans.containsKey("manifest.json"));
    return plans;
  }

  /// Identity includes both headers and the exact ordered file fingerprints.
  private static Map<String, JsonValue> identity(
      WorldLayout layout, JsonObject manifest, Map<String, byte[]> files) throws IOException {
    var fields = new LinkedHashMap<>(manifest.members());
    fields.remove("plan_id");
    fields.remove("info");
    fields.put("format", new JsonInteger(2));
    fields.put("world", new JsonString(layout.world()));
    fields.put("assembly", new JsonString("bay"));
    fields.put("model", new JsonString(ModelHash.read(layout, java.util.List.of()).orElseThrow()));
    var fingerprints = new LinkedHashMap<String, JsonValue>();
    files.forEach(
        (name, bytes) -> fingerprints.put(name, new JsonString(Fingerprint.of(bytes).text())));
    fields.put("files", new JsonObject(fingerprints));
    names(fields, "elements");
    names(fields, "releases");
    return fields;
  }

  /// Keep coordinates, payloads, block states, role IDs, list order and every other cell byte.
  private static byte[] cells(byte[] bytes) {
    var rows = (JsonArray) read(bytes);
    return CanonicalJson.write(
        new JsonArray(rows.elements().stream().map(WorldPlanCases::cell).toList()));
  }

  private static JsonValue cell(JsonValue value) {
    var fields = new LinkedHashMap<>(((JsonObject) value).members());
    if (fields.get("owner") instanceof JsonObject owner) {
      var projected = new LinkedHashMap<>(owner.members());
      projected.put("element", qualified(projected.get("element")));
      fields.put("owner", new JsonObject(projected));
    }
    names(fields, "co_owners");
    names(fields, "elements");
    return new JsonObject(fields);
  }

  private static void names(Map<String, JsonValue> fields, String key) {
    if (fields.get(key) instanceof JsonArray names) {
      fields.put(
          key, new JsonArray(names.elements().stream().map(WorldPlanCases::qualified).toList()));
    }
  }

  private static JsonValue qualified(JsonValue name) {
    return new JsonString("bay." + ((JsonString) name).value());
  }

  private static JsonObject object(byte[] bytes) {
    return (JsonObject) read(bytes);
  }

  private static JsonValue read(byte[] bytes) {
    return ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
  }

  /// The engine build identifies the class path of this run.
  private static String omitBuild(byte[] manifest) {
    return new String(manifest, java.nio.charset.StandardCharsets.UTF_8)
        .replaceAll("\"build\":\"sha256:[0-9a-f]{64}\"", "\"build\":\"\"");
  }
}
