package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.apply.ScriptedMod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// A site that uses the builder fixture component, whose plans `ae` applies to a scripted mod, so
/// its receipts and ownership index are the ones an apply makes.
record BuilderSite(Path root) {
  static final String COMPONENT = "fixture.builders";
  private static final ObjectMapper JSON = new ObjectMapper();

  /// A block of a snapshot that is not air.
  record Placed(long x, long y, long z, String block, Map<String, String> properties) {}

  /// Writes the component, its lock, the registry dump and the site, with no element yet.
  static BuilderSite install(Path path) throws IOException {
    Path root = Files.createDirectories(path).toRealPath();
    installComponent(root);
    PendingSolveSite.installStored(root);
    Files.writeString(
        root.resolve("site.ae"),
        """
        site town {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, 64, 0] max = [15, 79, 15] }
          uses = ["fixture.builders"]
        }
        """);
    return new BuilderSite(root);
  }

  /// Rewrites the design's elements, one declaration on each line.
  void design(String... elements) throws IOException {
    Files.writeString(root.resolve("design.ae"), String.join("\n", elements) + "\n");
  }

  /// Stores a snapshot of the chunk at the origin, from Y 64 and 16 high, that holds the blocks in
  /// air, and gives its hash.
  String snapshot(List<Placed> blocks) throws IOException {
    byte[] bytes = SnapshotBytes.of(64, 16, blocks);
    String hash = Fingerprint.of(bytes).digits();
    Files.write(root.resolve(".ae/snapshots/" + hash + ".json"), bytes);
    return hash;
  }

  /// The arguments of a command that reads the snapshot and the registry dump.
  List<String> stored(String snapshot, String... command) {
    var arguments = new ArrayList<>(List.of(command));
    arguments.addAll(List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY));
    return arguments;
  }

  /// The last event of `ae plan` on the snapshot.
  JsonNode plan(String snapshot) throws IOException {
    var run = CaseFiles.run(stored(snapshot, "--json", "plan"), root);
    return JSON.readTree(run.out().lines().toList().getLast());
  }

  /// Plans on the snapshot and applies the plan to a mod that writes every cell of it.
  void build(String snapshot) throws IOException {
    var run = CaseFiles.run(stored(snapshot, "--json", "plan"), root);
    assertEquals(0, run.status(), run::printed);
    JsonNode planned = JSON.readTree(run.out().lines().toList().getLast());
    String planId = planned.path("plan_id").asString();

    try (var mod = new ScriptedMod()) {
      mod.on("GET /v1/info", reply(200, info()));
      mod.on("GET /v1/registry", reply(200, registry()));
      mod.on("POST /v1/transactions", reply(202, done(planId)));
      Files.writeString(
          root.resolve("servers.json"),
          "{\"sandbox\":{\"key\":\"sandbox-key\",\"port\":"
              + mod.port()
              + ",\"sandbox\":true,\"sites\":[\""
              + root
              + "\"]}}");
      var applied =
          CaseFiles.run(
              List.of(
                  "--json", "apply", planId, "--server", "sandbox", "--servers", "servers.json"),
              root);
      assertEquals(0, applied.status(), applied::printed);
    }
  }

  private static ScriptedMod.Reply reply(int status, String body) {
    return new ScriptedMod.Reply(status, body);
  }

  private static String info() throws IOException {
    return Files.readString(PendingSolveSite.FIXTURES.resolve("streamed-fetch/info/response.json"));
  }

  private String registry() throws IOException {
    return Files.readString(root.resolve(".ae/registry/" + PendingSolveSite.REGISTRY + ".json"));
  }

  /// The state of a transaction that wrote the plan's cells, under the key of the next receipt.
  private String done(String planId) throws IOException {
    long receipts = 0;
    if (Files.isDirectory(root.resolve("receipts"))) {
      try (var listed = Files.list(root.resolve("receipts"))) {
        receipts = listed.count();
      }
    }
    String key = "%s:r-%012d".formatted(planId, receipts + 1);
    long cells = written(planId);
    return "{\"cells\":%d,\"finished_tick\":1728003,\"id\":\"tx-%s\",\"key\":\"%s\",\"request\":\"%s\",\"state\":\"done\",\"written\":%d}"
        .formatted(cells, sha256(key), key, ScriptedMod.LAST_POSTED, cells);
  }

  /// The count of the cells that the stored plan writes, which a plan that only releases has none
  /// of.
  private long written(String planId) throws IOException {
    Path cells = root.resolve(".ae/plans/" + planId + "/cells");
    long written = 0;
    if (!Files.isDirectory(cells)) return written;
    try (var listed = Files.list(cells)) {
      for (Path file : listed.sorted().toList()) {
        for (JsonNode cell : JSON.readTree(Files.readString(file))) {
          if (cell.path("kind").asString().equals("write")) written++;
        }
      }
    }
    return written;
  }

  private static String sha256(String text) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException missing) {
      throw new IllegalStateException("every Java platform provides SHA-256", missing);
    }
  }

  /// Packages the engine entry and the authoring entry in a locked component jar.
  private static void installComponent(Path root) throws IOException {
    String descriptor =
        "{\"id\":\"fixture.builders\",\"api\":\"0.5.15\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.builders.engine.Entry\",\"authoring\":{\"api\":\"0.2.8\","
            + "\"entry\":\"fixture.builders.authoring.Entry\",\"exports\":[]}}";
    byte[] authoring = FixtureZip.write(classes("fixture/builders/authoring/Entry"));
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : List.of("Entry", "Entry$Lamps", "Entry$Rail")) {
      entries.addAll(classes("fixture/builders/engine/" + name));
    }
    entries.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint fingerprint = Fingerprint.of(jar);

    Path components = Files.createDirectories(root.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        root.resolve("ae.lock"),
        "{\"components\":{\"fixture.builders\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
  }

  private static List<FixtureZip.Entry> classes(String name) throws IOException {
    String path = name + ".class";
    try (var input =
        Objects.requireNonNull(BuilderSite.class.getResourceAsStream("/" + path), path)) {
      return List.of(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
    }
  }

  /// The bytes of a stored snapshot of the chunks that hold the blocks, and at least the chunk at
  /// the origin.
  static final class SnapshotBytes {
    private static final int SIDE = 16;

    private SnapshotBytes() {}

    static byte[] of(long minY, long height, List<Placed> blocks) {
      long maxCx = 0;
      for (Placed block : blocks) {
        maxCx = Math.max(maxCx, Math.floorDiv(block.x(), SIDE));
      }

      var chunks = new ArrayList<JsonValue>();
      for (long cx = 0; cx <= maxCx; cx++) {
        chunks.add(chunk(cx, minY, height, blocks));
      }
      var box =
          object(
              "count_x",
              new JsonInteger(maxCx + 1),
              "count_z",
              new JsonInteger(1),
              "cx",
              new JsonInteger(0),
              "cz",
              new JsonInteger(0));
      return CanonicalJson.write(
          new JsonObject(
              Map.of(
                  "box",
                  box,
                  "chunks",
                  new JsonArray(chunks),
                  "dimension",
                  new JsonString("minecraft:overworld"),
                  "height",
                  new JsonInteger(height),
                  "min_y",
                  new JsonInteger(minY),
                  "tick",
                  new JsonInteger(1200))));
    }

    /// One chunk, its cells in y, z, x order as runs of an index into its palette and a length. The
    /// palette lists each state where the cells first hold it.
    private static JsonValue chunk(long cx, long minY, long height, List<Placed> blocks) {
      var palette = new ArrayList<JsonValue>();
      var indexes = new LinkedHashMap<JsonValue, Integer>();
      var placed = new LinkedHashMap<Long, JsonValue>();
      JsonValue air = state("minecraft:air", Map.of());
      for (Placed block : blocks) {
        if (Math.floorDiv(block.x(), SIDE) != cx) continue;
        long at = ((block.y() - minY) * SIDE + block.z()) * SIDE + Math.floorMod(block.x(), SIDE);
        placed.put(at, state(block.block(), block.properties()));
      }

      var runs = new ArrayList<JsonValue>();
      int current = 0;
      long length = 0;
      for (long at = 0; at < height * SIDE * SIDE; at++) {
        JsonValue state = placed.getOrDefault(at, air);
        int index =
            indexes.computeIfAbsent(
                state,
                added -> {
                  palette.add(added);
                  return palette.size() - 1;
                });
        if (index != current && length > 0) {
          runs.add(new JsonInteger(current));
          runs.add(new JsonInteger(length));
          length = 0;
        }
        current = index;
        length++;
      }
      runs.add(new JsonInteger(current));
      runs.add(new JsonInteger(length));

      return new JsonObject(
          Map.of(
              "chunk",
              new JsonArray(List.of(new JsonInteger(cx), new JsonInteger(0))),
              "palette",
              new JsonArray(palette),
              "runs",
              new JsonArray(runs),
              "status",
              new JsonString("ok")));
    }

    private static JsonValue state(String block, Map<String, String> properties) {
      var values = new LinkedHashMap<String, JsonValue>();
      properties.forEach((name, value) -> values.put(name, new JsonString(value)));
      return object("block", new JsonString(block), "properties", new JsonObject(values));
    }

    private static JsonObject object(Object... pairs) {
      var members = new LinkedHashMap<String, JsonValue>();
      for (int i = 0; i < pairs.length; i += 2) {
        members.put((String) pairs[i], (JsonValue) pairs[i + 1]);
      }
      return new JsonObject(members);
    }
  }
}
