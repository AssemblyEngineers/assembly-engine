package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.world.WorldConversion;

/// Project the fixture's named inputs and expected changes independently of the command under test.
final class WorldHistoryCases {
  static final String ENTRIES = ".ae-world/history/entries/";
  static final String OWNERSHIP = ".ae-world/ownership/";
  static final String LOCK = OWNERSHIP + "lock";
  static final String LEGACY = ".ae-world/history/legacy/plans/";
  private static final String MANIFEST = "index/manifest.json";
  private static final String PENDING = ".ae/index/pending.json";
  private static final String STAGED = ".ae/index/staged/";
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private final WorldLayout layout;
  private final Map<String, byte[]> original;
  private final Map<String, byte[]> started;
  private final boolean staged;
  private final Map<String, String> digests = new TreeMap<>();

  private WorldHistoryCases(WorldLayout layout, Map<String, byte[]> original, boolean staged)
      throws IOException {
    this.layout = layout;
    this.original = original;
    this.staged = staged;
    started = CaseFiles.read(layout.root());
  }

  /// Conversion must admit a settled store unchanged. For a fault or interrupted transaction,
  /// convert the original source first, then stage the uncommitted evidence as world records.
  static WorldHistoryCases install(Path work) throws IOException {
    return install(work, false);
  }

  /// The caller identifies the fault or ongoing operation from its fixture before conversion. An
  /// unexpected conversion refusal in a settled fixture must fail that test.
  static WorldHistoryCases install(Path work, boolean staged) throws IOException {
    var original = CaseFiles.read(work);
    var preview = (JsonObject) WorldConversion.preview(work, "bay").members().get("preview");
    var refusals = (JsonArray) preview.members().get("refusals");
    if (staged) {
      for (var value : refusals.elements()) {
        var path = ((JsonString) ((JsonObject) value).members().get("path")).value();
        assertTrue(
            path.startsWith("receipts")
                || path.startsWith("index")
                || path.startsWith(".ae/index/"),
            () -> "Unexpected conversion refusal " + value);
      }
      for (String name : java.util.List.of("receipts", "index", ".ae/index")) {
        if (Files.exists(work.resolve(name))) CaseFiles.delete(work.resolve(name));
      }
    } else {
      assertTrue(
          refusals.elements().isEmpty(), () -> "Settled history refused conversion " + refusals);
    }
    WorldPlanCases.convert(work);
    var layout = WorldLayout.open(work);
    if (staged) {
      var history = new WorldHistoryCases(layout, original, true);
      var projected = new TreeMap<String, byte[]>();
      history.project(original, projected);
      if (original.containsKey(PENDING)) history.pending(projected);
      write(work, projected);
    } else {
      long count =
          original.keySet().stream()
              .filter(path -> path.startsWith("receipts/") && path.endsWith("/receipt.json"))
              .count();
      assertEquals(count, layout.legacyHistory().orElseThrow().receipts(), "imported sequence");
      for (var file : original.entrySet()) {
        if (historyFile(file.getKey())) {
          assertArrayEquals(
              file.getValue(), Files.readAllBytes(work.resolve(paths(file.getKey()))));
        }
      }
    }
    return new WorldHistoryCases(layout, original, staged);
  }

  private static void write(Path root, Map<String, byte[]> files) throws IOException {
    for (var file : files.entrySet()) {
      Path target = root.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
  }

  WorldApplyPlan prepareApply(String selector, Map<String, byte[]> overlay) throws IOException {
    var source = new TreeMap<>(original);
    source.putAll(overlay);
    var plan = WorldApplyPlan.install(layout, source, selector);
    if (staged) {
      plan.project(original, Map.of());
      project(original, started);
      write(layout.root(), started);
    }
    for (var entry : overlay.entrySet()) {
      String path = entry.getKey();
      if (path.endsWith("/receipt.json")) continue;
      byte[] bytes = entry.getValue();
      if (path.startsWith(".ae/reviews/")) {
        bytes =
            plan.output(new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
      }
      String target =
          path.equals("ae.lock") ? "world.lock" : plan.output(path).replace(".ae/", ".ae-world/");
      if (plan.projects(target) && !target.contains("/renders/")) continue;
      started.put(target, bytes);
      write(layout.root(), Map.of(target, bytes));
    }
    for (var file : CaseFiles.read(layout.root()).entrySet()) {
      if (file.getKey().startsWith(".ae-world/plans/")) started.put(file.getKey(), file.getValue());
    }
    return plan;
  }

  private static boolean historyFile(String path) {
    return path.startsWith("receipts/") || path.startsWith("index/");
  }

  /// A historical rollback can rely on review images even when its plan directory is absent.
  void stageRollback(Map<String, byte[]> overlay) throws IOException {
    for (var file : overlay.entrySet()) {
      String name = file.getKey();
      String target = name.equals("ae.lock") ? "world.lock" : reviewPath(name);
      byte[] bytes = file.getValue();
      if (name.startsWith(".ae/reviews/")) bytes = review(bytes);
      started.put(target, bytes);
      write(layout.root(), Map.of(target, bytes));
    }
  }

  private byte[] review(byte[] bytes) {
    return reviewPath(new String(bytes, StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8);
  }

  private String reviewPath(String text) {
    String value = text.replace(".ae/reviews/", ".ae-world/reviews/");
    for (String id : layout.legacyHistory().orElseThrow().plans().keySet()) {
      value = value.replace(".ae/plans/" + id, LEGACY + id);
    }
    return value.replace(".ae/plans/", ".ae-world/plans/");
  }

  static String paths(String text) {
    return text.replace("AE5006 unknown at .ae/plans/", "AE5006 unknown at .ae-world/plans/")
        .replace("AE5006 unknown .ae/plans/", "AE5006 unknown .ae-world/plans/")
        .replace("\"path\":\".ae/plans/", "\"path\":\".ae-world/plans/")
        .replace(".ae/plans/", LEGACY)
        .replace(".ae/reviews/", ".ae-world/reviews/")
        .replace(".ae/snapshots/", ".ae-world/snapshots/")
        .replace(".ae/components/", ".ae-world/components/")
        .replace(".ae/libraries/", ".ae-world/libraries/")
        .replace(".ae/index/", OWNERSHIP)
        .replace("receipts/", ENTRIES)
        .replace("index/", OWNERSHIP)
        .replace(" at receipts:", " at .ae-world/history/entries:")
        .replace(" at index:", " at .ae-world/ownership:")
        .replace("\"path\":\"index\"", "\"path\":\".ae-world/ownership\"")
        .replace("\"path\":\"receipts\"", "\"path\":\".ae-world/history/entries\"")
        .replace(" receipts -", " .ae-world/history/entries -")
        .replace(" index -", " .ae-world/ownership -");
  }

  /// Keep every imported file immutable, even when an old golden records an in-place reversal.
  Map<String, byte[]> expected(Map<String, byte[]> end) throws IOException {
    var expected = new TreeMap<>(started);
    if (end.containsKey(PENDING)) return expected;
    expected.keySet().removeIf(path -> path.startsWith(OWNERSHIP) || path.startsWith(ENTRIES));
    project(end, expected);
    if (expected.containsKey(OWNERSHIP + "manifest.json")
        && java.util.Arrays.equals(original.get(MANIFEST), end.get(MANIFEST))
        && started.containsKey(OWNERSHIP + "scope.json")) {
      expected.put(OWNERSHIP + "scope.json", started.get(OWNERSHIP + "scope.json"));
    }
    return expected;
  }

  Map<String, byte[]> original() {
    return new TreeMap<>(original);
  }

  /// Only the imported prefix keeps its old transaction keys when the plan is published again.
  Map<String, byte[]> imported() {
    return staged ? Map.of() : original;
  }

  /// A stopped apply with an available plan must refer to the format 2 publication when it is
  /// recovered. A rollback and a missing historical plan retain their original identities.
  WorldApplyPlan recoveryPlan() throws IOException {
    if (WorldSettlementCases.pending(original)) {
      for (String id : layout.legacyHistory().orElseThrow().plans().keySet()) {
        if (original.containsKey(".ae/plans/" + id + "/manifest.json")) {
          return prepareApply(id, Map.of());
        }
      }
    }
    return WorldApplyPlan.unchanged();
  }

  /// A journal names staged bytes by their exact fingerprints, including the manifest and any
  /// acceptance. Retain its receipt and chunk bytes, projecting only the changed files.
  private void pending(Map<String, byte[]> target) {
    var fields = fields(original.get(PENDING));
    var files = ((JsonObject) fields.get("files")).members();
    var projected = new LinkedHashMap<String, JsonValue>();
    var fingerprint = (JsonString) fields.get("after");
    byte[] manifest = manifest(staged(fingerprint));
    digests.put(fingerprint.value(), Fingerprint.of(manifest).text());
    fields.put("after", projected(fingerprint));
    for (var file : files.entrySet()) {
      String name = file.getKey();
      byte[] bytes = staged((JsonString) file.getValue());
      if (name.equals("manifest.json")) bytes = manifest;
      if (name.startsWith("accepted/")) bytes = acceptance("index/" + name, bytes);
      var hash = Fingerprint.of(bytes);
      target.put(OWNERSHIP + "staged/" + hash.digits(), bytes);
      projected.put(name, new JsonString(hash.text()));
    }
    fields.put("files", new JsonObject(projected));
    target.put(OWNERSHIP + "pending.json", CanonicalJson.write(new JsonObject(fields)));
  }

  private byte[] staged(JsonString hash) {
    var bytes = original.get(STAGED + hash.value().substring("sha256:".length()));
    org.junit.jupiter.api.Assertions.assertEquals(hash.value(), Fingerprint.of(bytes).text());
    return bytes;
  }

  private void project(Map<String, byte[]> files, Map<String, byte[]> target) throws IOException {
    if (digests.isEmpty()) loadManifests();
    if (files.containsKey(MANIFEST)) {
      byte[] manifest = files.get(MANIFEST);
      byte[] projected = manifest(manifest);
      target.put(OWNERSHIP + "manifest.json", projected);
      digests.put(Fingerprint.of(manifest).text(), Fingerprint.of(projected).text());
    }
    for (var file : files.entrySet()) {
      String path = file.getKey();
      if (!historyFile(path) || path.equals(MANIFEST)) continue;
      byte[] data = file.getValue();
      if (path.startsWith("receipts/") && path.endsWith("/receipt.json")) {
        data = receipt(path, data);
      } else if (path.endsWith("/review.json") && !original.containsKey(path)) {
        data = review(data);
      } else if (path.startsWith("index/accepted/")) {
        data = acceptance(path, data);
      }
      target.put(paths(path), data);
    }
  }

  /// A staged receipt may point to an intermediate manifest, even when the final fixture holds only
  /// the last one. Identify the original bytes by fingerprint, never by a guessed sequence.
  private void loadManifests() throws IOException {
    try (var entries = Files.list(FIXTURES.resolve("index"))) {
      for (Path fixture : entries.toList()) {
        Path file = fixture.resolve(MANIFEST);
        if (!Files.isRegularFile(file)) continue;
        byte[] bytes = Files.readAllBytes(file);
        digests.put(Fingerprint.of(bytes).text(), Fingerprint.of(manifest(bytes)).text());
      }
    }
  }

  private byte[] manifest(byte[] bytes) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted)) return bytes;
    if (java.util.Arrays.equals(bytes, original.get(MANIFEST))
        && layout.legacyHistory().orElseThrow().manifest().isPresent()) return bytes;
    var fields = fields(bytes);
    if (fields.get("elements") instanceof JsonObject table) {
      var names = new LinkedHashMap<String, JsonValue>();
      table.members().forEach((name, id) -> names.put(layout.assembly() + "." + name, id));
      fields.put("elements", new JsonObject(names));
    }
    return worldBytes(fields);
  }

  private byte[] receipt(String path, byte[] bytes) throws IOException {
    if (!staged && original.containsKey(path)) {
      return original.get(path);
    }
    var fields = fields(bytes);
    fields.put("assembly", new JsonString(layout.assembly()));
    if (!original.containsKey(path)) fields.put("ae_version", version());
    if (fields.get("index") instanceof JsonObject index) {
      var value = (JsonString) index.members().get("after");
      fields.put("index", new JsonObject(Map.of("after", projected(value))));
    }
    return worldBytes(fields);
  }

  private byte[] acceptance(String path, byte[] bytes) {
    if (!(CanonicalJson.read(bytes) instanceof ReadResult.Accepted)) return bytes;
    if (!staged && original.containsKey(path)) {
      return bytes;
    }
    var fields = fields(bytes);
    fields.put("after", projected((JsonString) fields.get("after")));
    var rows = (JsonArray) fields.get("records");
    fields.put("records", new JsonArray(rows.elements().stream().map(this::owner).toList()));
    return worldBytes(fields);
  }

  private JsonValue owner(JsonValue row) {
    var fields = new LinkedHashMap<>(((JsonObject) row).members());
    fields.put("element", qualified(fields.get("element")));
    var coOwners = (JsonArray) fields.get("co_owners");
    fields.put(
        "co_owners", new JsonArray(coOwners.elements().stream().map(this::qualified).toList()));
    return new JsonObject(fields);
  }

  private JsonValue qualified(JsonValue name) {
    return new JsonString(layout.assembly() + "." + ((JsonString) name).value());
  }

  private JsonString projected(JsonString value) {
    return new JsonString(digests.getOrDefault(value.value(), value.value()));
  }

  private byte[] worldBytes(Map<String, JsonValue> fields) {
    fields.put("format", new JsonInteger(2));
    fields.put("world", new JsonString(layout.world()));
    return CanonicalJson.write(new JsonObject(fields));
  }

  private static Map<String, JsonValue> fields(byte[] bytes) {
    var object = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value();
    return new LinkedHashMap<>(object.members());
  }

  private static JsonString version() throws IOException {
    try (var input = ReceiptStore.class.getResourceAsStream("version.txt")) {
      return new JsonString(new String(input.readAllBytes(), StandardCharsets.UTF_8).strip());
    }
  }
}
