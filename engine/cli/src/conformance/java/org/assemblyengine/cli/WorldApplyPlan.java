package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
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
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.directory.PlanReader;

/// The selected plan may be an independently supplied fault case. Project its directory, keeping
/// the original order, physical payload, registry and all supplied render bytes.
final class WorldApplyPlan {
  private static final String PLANS = ".ae/plans/";
  private final String original;
  private final String current;
  private final Map<String, String> wire = new LinkedHashMap<>();

  private WorldApplyPlan(String original, String current) {
    this.original = original;
    this.current = current;
  }

  /// Reconciliation can use the original key when the receipt names no available plan.
  static WorldApplyPlan unchanged() {
    return new WorldApplyPlan("", "");
  }

  /// Script each recorded lookup using the same key and evidence projection as the sent request.
  void lookups(Path fixtures, Path directory, ScriptedMod mod, String name) throws IOException {
    String prefix = name + "-lookup.";
    try (var entries = Files.list(directory)) {
      for (var answer : entries.sorted().toList()) {
        String file = answer.getFileName().toString();
        if (!file.startsWith(prefix) || !file.endsWith(".json")) continue;
        String id = file.substring(prefix.length(), file.length() - ".json".length());
        Path store = fixtures.resolve(CaseFiles.text(directory.resolve("receipts.base")).strip());
        String request = CaseFiles.text(store.resolve("receipts/" + id + "/request.json"));
        String key = CaseFiles.members(request).get("key").replace("\"", "");
        Path status = directory.resolve(prefix + id + ".status");
        int code = Files.exists(status) ? Integer.parseInt(CaseFiles.text(status).strip()) : 200;
        mod.on(
            "GET /v1/transactions/" + output(transaction(key)),
            new ScriptedMod.Reply(code, output(CaseFiles.text(answer))));
      }
    }
  }

  static WorldApplyPlan install(WorldLayout layout, Map<String, byte[]> files, String selector)
      throws IOException {
    var matches =
        files.keySet().stream()
            .filter(path -> path.startsWith(PLANS + selector) && path.endsWith("/manifest.json"))
            .toList();
    if (matches.size() != 1) return new WorldApplyPlan(selector, selector);
    String path = matches.getFirst();
    String old = path.substring(PLANS.length(), path.lastIndexOf('/'));
    String prefix = PLANS + old + "/";
    var identity = fields(files.get(path));
    var info = identity.remove("info");
    identity.remove("plan_id");
    assertEquals(old, PlanReader.idOf(identity));
    var projected = new TreeMap<String, byte[]>();
    var hashes = new LinkedHashMap<String, JsonValue>();
    for (var entry : ((JsonObject) identity.get("files")).members().entrySet()) {
      String name = entry.getKey();
      byte[] bytes = files.get(prefix + name);
      assertEquals(entry.getValue(), new JsonString(Fingerprint.of(bytes).text()), name);
      if (name.startsWith("cells/")) bytes = cells(bytes);
      projected.put(name, bytes);
      hashes.put(name, new JsonString(Fingerprint.of(bytes).text()));
    }
    identity.put("files", new JsonObject(hashes));
    identity.put("format", new JsonInteger(2));
    identity.put("world", new JsonString(layout.world()));
    identity.put("assembly", new JsonString(layout.assembly()));
    identity.put("model", new JsonString(ModelHash.read(layout, List.of()).orElseThrow()));
    names(identity, "elements");
    names(identity, "releases");
    String id = PlanReader.idOf(identity);
    var selected = new TreeMap<String, byte[]>();
    files.forEach((name, bytes) -> {
      if (name.startsWith(prefix)) selected.put(name, bytes);
    });
    assertEquals(WorldPlanCases.expectedId(layout, selected), id);
    identity.put("plan_id", new JsonString(id));
    identity.put("info", info);
    projected.put("manifest.json", CanonicalJson.write(new JsonObject(identity)));
    Path target = layout.store().resolve("plans").resolve(id);
    for (var entry : projected.entrySet()) {
      Path file = target.resolve(entry.getKey());
      Files.createDirectories(file.getParent());
      Files.write(file, entry.getValue());
    }
    return new WorldApplyPlan(old, id);
  }

  private static byte[] cells(byte[] bytes) {
    var cells = (JsonArray) read(bytes);
    return CanonicalJson.write(
        new JsonArray(cells.elements().stream().map(WorldApplyPlan::cell).toList()));
  }

  private static JsonValue cell(JsonValue row) {
    var fields = new LinkedHashMap<>(((JsonObject) row).members());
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
          key, new JsonArray(names.elements().stream().map(WorldApplyPlan::qualified).toList()));
    }
  }

  private static JsonValue qualified(JsonValue value) {
    return new JsonString("bay." + ((JsonString) value).value());
  }

  private static JsonValue read(byte[] bytes) {
    return ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
  }

  private static Map<String, JsonValue> fields(byte[] bytes) {
    return new LinkedHashMap<>(((JsonObject) read(bytes)).members());
  }

  /// Preserve the selector length and distinguish a genuinely unknown prefix from a selected ID.
  String selector(String value) {
    return original.startsWith(value) ? current.substring(0, value.length()) : value;
  }

  boolean projects(String path) {
    return !original.equals(current) && path.startsWith(".ae-world/plans/" + current + "/");
  }

  String output(String text) {
    String value =
        text.replace(".ae/plans/" + original, ".ae-world/plans/" + current)
            .replace(".ae/plans/", ".ae-world/plans/")
            .replace(original, current)
            .replace(".ae/protections.json", ".ae-world/protections.json");
    if (value.contains("AE5002 dimension_path")) {
      // The world reader checks the assembly dimension before an apply can inspect a server.
      value =
          value
              .replace("AE5002 dimension_path", "AE5006 invalid_members")
              .replace("cannot be applied: dimension_path", "cannot be read: invalid_members");
    }
    if (text.contains("The cells ")) {
      value = value.replace("The cells ", "The cells bay.");
    }
    if (!original.equals(current)) {
      for (int length = 3; length < original.length(); length++) {
        String prefix = original.substring(0, length);
        if (text.contains("\"" + prefix + "\"")) {
          value = value.replace("\"" + prefix + "\"", "\"" + current.substring(0, length) + "\"");
        }
      }
    }
    for (var entry : wire.entrySet()) value = value.replace(entry.getKey(), entry.getValue());
    return WorldHistoryCases.paths(value);
  }

  /// A new transaction changes only the key and its dependent fingerprints. The body of every
  /// request, including an invalid answer's distinct request digest, remains fixture evidence.
  void project(Map<String, byte[]> files, Map<String, byte[]> imported) {
    for (var entry : files.entrySet()) {
      String path = entry.getKey();
      if (!path.endsWith("/request.json") || imported.containsKey(path)) continue;
      byte[] request = entry.getValue();
      var members = fields(request);
      var key = (JsonString) members.get("key");
      if (!key.value().startsWith(original + ":")) continue;
      String next = current + key.value().substring(original.length());
      members.put("key", new JsonString(next));
      byte[] updated = CanonicalJson.write(new JsonObject(members));
      wire.put(transaction(key.value()), transaction(next));
      wire.put(Fingerprint.of(request).text(), Fingerprint.of(updated).text());
      entry.setValue(updated);
    }
    for (var entry : files.entrySet()) {
      String path = entry.getKey();
      if (imported.containsKey(path)) continue;
      if (path.endsWith("/receipt.json") || path.endsWith("/review.json")) {
        entry.setValue(
            output(new String(entry.getValue(), StandardCharsets.UTF_8))
                .getBytes(StandardCharsets.UTF_8));
      }
    }
  }

  private static String transaction(String key) {
    return "tx-" + Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).digits();
  }
}
