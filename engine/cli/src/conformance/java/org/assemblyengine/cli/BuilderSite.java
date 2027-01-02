package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.apply.JsonPaths;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.plan.element.SolvedData;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// A site that uses the builder fixture component, whose plans `ae` applies to a scripted mod, so
/// its receipts and ownership index are the ones an apply makes.
///
/// @param registry the name of the stored registry dump that the site's plans read
record BuilderSite(Path root, String registry) {
  static final String COMPONENT = "fixture.builders";
  private static final ObjectMapper JSON = new ObjectMapper();

  /// A site over the registry dump of the pending solve cases.
  BuilderSite(Path root) {
    this(root, PendingSolveSite.REGISTRY);
  }

  /// A block of a snapshot that is not air, with its payload in base64 when it has one.
  record Placed(
      long x,
      long y,
      long z,
      String block,
      Map<String, String> properties,
      Optional<String> payload) {
    Placed(long x, long y, long z, String block, Map<String, String> properties) {
      this(x, y, z, block, properties, Optional.empty());
    }
  }

  /// Writes the component, its lock, the registry dump and the site, with no element yet.
  static BuilderSite install(Path path) throws IOException {
    Path root = Files.createDirectories(path).toRealPath();
    installComponent(root.resolve(".ae"), root.resolve("ae.lock"));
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

  /// Create matching world evidence for the guarded review's separate ownership fixture.
  static BuilderSite installWorld(Path path) throws IOException {
    Path root = Files.createDirectories(path).toRealPath();
    Path store = PendingSolveSite.installWorld(root, "\"fixture.builders\"");
    installComponent(store, root.resolve("world.lock"));
    return new BuilderSite(root);
  }

  private boolean world() {
    return Files.exists(root.resolve("world.ae"));
  }

  private Path store() {
    return root.resolve(world() ? ".ae-world" : ".ae");
  }

  /// Rewrites the design's elements, one declaration on each line.
  void design(String... elements) throws IOException {
    Files.writeString(
        root.resolve(world() ? "bay/design.ae" : "design.ae"), String.join("\n", elements) + "\n");
  }

  /// Stores a snapshot of the chunk at the origin, from Y 64 and 16 high, that holds the blocks in
  /// air, and gives its hash.
  String snapshot(List<Placed> blocks) throws IOException {
    return stored(SnapshotBytes.of("minecraft:overworld", 64, 16, blocks));
  }

  /// The same, taken after the applies that [#build] makes, as accepting drift needs.
  String laterSnapshot(List<Placed> blocks) throws IOException {
    byte[] bytes = SnapshotBytes.of("minecraft:overworld", 64, 16, blocks);
    String text = new String(bytes, StandardCharsets.UTF_8);
    return stored(
        text.replace("\"tick\":1200", "\"tick\":1800000").getBytes(StandardCharsets.UTF_8));
  }

  private String stored(byte[] bytes) throws IOException {
    String hash = Fingerprint.of(bytes).digits();
    Files.write(store().resolve("snapshots/" + hash + ".json"), bytes);
    return hash;
  }

  /// The arguments of a command that reads the snapshot and the registry dump.
  List<String> stored(String snapshot, String... command) {
    var arguments = new ArrayList<>(List.of(command));
    if (world() && !arguments.isEmpty()) arguments.addAll(List.of("--assembly", "bay"));
    arguments.addAll(List.of("--snapshot", snapshot, "--registry", registry));
    return arguments;
  }

  /// The last event of `ae plan` on the snapshot.
  JsonNode plan(String snapshot) throws IOException {
    var command = stored(snapshot, "--json", "plan");
    var run = CaseFiles.run(command, root);
    return JSON.readTree(run.out().lines().toList().getLast());
  }

  /// Stores a snapshot of the blocks in the nether.
  String netherSnapshot(List<Placed> blocks) throws IOException {
    return stored(SnapshotBytes.of("minecraft:the_nether", 64, 16, blocks));
  }

  /// Solves the bridge on the snapshot and puts the solved file in the design, as a review does.
  void solve(String snapshot) throws IOException {
    solve("bridge", snapshot);
  }

  /// The same, of the bridge of that name.
  void solve(String element, String snapshot) throws IOException {
    solve(element, "bridge", snapshot);
  }

  /// Solves the bridge with the solver that asks which blocks are its own.
  void solveForOwnBlocks(String snapshot) throws IOException {
    solve("bridge", "own", snapshot);
  }

  /// Solves the bridge of that name with the solver that asks for first blocks.
  void solveForFirstBlocks(String element, String snapshot) throws IOException {
    solve(element, "first", snapshot);
  }

  /// Solve with one of the bridge's questions on the selected snapshot.
  void solve(String element, String solver, String snapshot) throws IOException {
    var run =
        CaseFiles.run(
            stored(
                snapshot, "--json", "solve", element, "--component", COMPONENT, "--solver", solver),
            root);
    assertEquals(0, run.status(), run::printed);
    JsonNode result = JSON.readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    if (world()) {
      StaleAcceptance.WorldReview.read(root, List.of(WorldSolverFixture.offer(result)))
          .commit(stored(snapshot));
      return;
    }
    JsonNode file = result.path("edit").path("documentChanges").get(0);
    Path source = Path.of(URI.create(file.path("oldUri").asString()));
    Path destination = Path.of(URI.create(file.path("newUri").asString()));
    Files.createDirectories(Objects.requireNonNull(destination.getParent()));
    Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING);
  }

  /// What the saved solve of the bridge was told, a line for each cell that has an answer.
  String answers() throws IOException {
    byte[] file =
        Files.readAllBytes(
            root.resolve(world() ? "bay/data/solved/bridge.answer" : "data/solved/bridge.answer"));
    return new String(SolvedData.read(file).orElseThrow().payload(), StandardCharsets.UTF_8);
  }

  /// The elements whose solved files a plan on the snapshot finds stale.
  List<String> stale(String snapshot) throws IOException {
    if (world()
        && org.assemblyengine.engine.history.PendingOperation.read(
                org.assemblyengine.engine.WorldLayout.open(root))
            .isPresent()) {
      return pendingStale(snapshot);
    }
    var found = new ArrayList<String>();
    for (JsonNode finding : plan(snapshot).path("findings")) {
      if (finding.path("code").asString().equals("AE3005")) {
        assertEquals("stale", finding.path("cause").asString(), finding::toString);
        found.add(finding.path("name").asString());
      }
    }
    return found;
  }

  /// Pending work blocks publication but editor checking still reports the live solver verdicts.
  private List<String> pendingStale(String snapshot) throws IOException {
    var inputs =
        new org.assemblyengine.engine.editor.EditorInputs(
            org.assemblyengine.engine.command.DigestPrefix.parse(snapshot),
            org.assemblyengine.engine.command.DigestPrefix.parse(registry));
    var result = WorldSolverFixture.jobs(root).engine().compileForEditor(inputs, Map.of());
    return result.blocking().findings().stream()
        .filter(finding -> finding.code().text().equals("AE3005"))
        .map(org.assemblyengine.engine.core.Finding.Named.class::cast)
        .map(finding -> {
          assertEquals("stale", finding.cause().text());
          return finding.name();
        })
        .toList();
  }

  /// The count of the cells that a plan on the snapshot writes.
  long writes(String snapshot) throws IOException {
    return written(planned(snapshot));
  }

  /// Plans on the snapshot and applies the plan to a mod that writes every cell of it. Returns the
  /// plan's name.
  String build(String snapshot) throws IOException {
    String planId = planned(snapshot);
    try (var mod = mod()) {
      mod.on("POST /v1/transactions", reply(202, done(planId, receipts() + 1, posted())));
      // An apply reads the cells that its plan adopts before it sends anything.
      mod.on(
          "GET /v1/snapshot",
          reply(200, Files.readString(store().resolve("snapshots/" + snapshot + ".json"))));
      var applied = against("apply", planId);
      assertEquals(0, applied.status(), applied::printed);
    }
    return planId;
  }

  /// Plans on the snapshot and applies the plan to a mod whose answer to the transaction is lost,
  /// which leaves the receipt prepared. Returns the plan's name.
  String buildAndLoseTheAnswer(String snapshot) throws IOException {
    String planId = planned(snapshot);
    try (var mod = mod()) {
      mod.on("POST /v1/transactions", ScriptedMod.Reply.disconnect());
      var applied = against("apply", planId);
      assertNotEquals(0, applied.status(), applied::printed);
    }
    return planId;
  }

  /// Plans on the snapshot in stages of one cell. Returns the plan's name.
  private String plannedInStages(String snapshot) throws IOException {
    var arguments = new ArrayList<>(stored(snapshot, "--json", "plan"));
    arguments.addAll(List.of("--stage", "1"));
    var run = CaseFiles.run(arguments, root);
    assertEquals(0, run.status(), run::printed);
    return JSON.readTree(run.out().lines().toList().getLast()).path("plan_id").asString();
  }

  /// Plans on the snapshot in stages of one cell and applies every stage to a mod that writes it.
  void buildInStages(String snapshot) throws IOException {
    String planId = plannedInStages(snapshot);
    try (var mod = mod()) {
      var replies = new ScriptedMod.Reply[Math.toIntExact(written(planId))];
      for (int stage = 0; stage < replies.length; stage++) {
        replies[stage] = reply(202, done(planId, receipts() + 1 + stage, posted(), 1));
      }

      mod.on("POST /v1/transactions", replies);
      var applied = against("apply", planId);
      assertEquals(0, applied.status(), applied::printed);
    }
  }

  /// Plans on the snapshot in stages of one cell and applies the plan to a mod that writes the
  /// first stage and then fails, leaving `skipped`, a list of positions, as it found them.
  void buildUntilTheSecondStageFails(String snapshot, String skipped) throws IOException {
    String planId = plannedInStages(snapshot);
    try (var mod = mod()) {
      long first = receipts() + 1;
      mod.on(
          "POST /v1/transactions",
          reply(202, done(planId, first, posted(), 1)),
          reply(202, failed(planId, first + 1, posted(), 1, skipped)));
      var applied = against("apply", planId);
      assertNotEquals(0, applied.status(), applied::printed);
    }
  }

  /// Settle the last receipt, whose answer was lost, against a mod that says its transaction
  /// failed.
  CaseFiles.Run settleAsFailed(String planId, String skipped) throws IOException {
    long open = receipts();
    String receipt = Files.readString(receipt(open));
    var prepared = JSON.readTree(receipt);
    assertEquals("prepared", prepared.path("state").asString());
    assertEquals(planId, prepared.path("plan_id").asString());
    String request = prepared.path("request").asString();
    Path file = receipt(open).resolveSibling("request.json");
    assertEquals(request, Fingerprint.of(Files.readAllBytes(file)).text());
    String key = "%s:r-%012d".formatted(planId, open);
    try (var mod = mod()) {
      String result = failed(planId, open, request, written(planId), skipped);
      mod.on("GET /v1/transactions/tx-" + sha256(key), reply(200, result));
      var settled = CaseFiles.run(List.of("--json", "world", "settle"), root);
      var retained = JSON.readTree(Files.readString(receipt(open)));
      assertEquals("failed", retained.path("state").asString());
      assertEquals(JSON.readTree(result), retained.path("result"));
      assertEquals(request, Fingerprint.of(Files.readAllBytes(file)).text());
      assertEquals(open, receipts());
      return settled;
    }
  }

  /// Runs `ae apply` of a plan, or `ae rollback` of a receipt, against a mod that says the last
  /// receipt's transaction ended done and writes any other one.
  CaseFiles.Run settle(String command, String argument, String planId) throws IOException {
    long open = receipts();
    String receipt = Files.readString(receipt(open));
    String key = "%s:r-%012d".formatted(planId, open);
    try (var mod = mod()) {
      mod.on(
          "GET /v1/transactions/tx-" + sha256(key),
          reply(200, done(planId, open, JSON.readTree(receipt).path("request").asString())));
      mod.on("POST /v1/transactions", reply(202, done(planId, open + 1, posted())));
      if (world()) {
        var settled = CaseFiles.run(List.of("--json", "world", "settle"), root);
        assertEquals(0, settled.status(), settled::printed);
      }
      return against(command, argument);
    }
  }

  /// Rolls back the receipt of a plan through a mod that puts back every cell of it.
  void rollback(String receipt, String planId) throws IOException {
    try (var mod = mod()) {
      mod.on("POST /v1/transactions", reply(202, done(planId, receipts() + 1, posted())));
      var rolled = against("rollback", receipt);
      assertEquals(0, rolled.status(), rolled::printed);
    }
  }

  /// Rolls back the last receipt, which applied the plan, against a mod that fails the transaction,
  /// having changed nothing.
  void rollbackFails(String planId) throws IOException {
    long last = receipts();
    try (var mod = mod()) {
      mod.on(
          "POST /v1/transactions",
          reply(202, failed(planId, last + 1, posted(), written(planId), "[]")));
      var rolled = against("rollback", "r-%012d".formatted(last));
      assertNotEquals(0, rolled.status(), rolled::printed);
    }
  }

  /// Rolls back the last receipt, which applied the plan, in the tick given.
  void rollbackLast(String planId, long finishedTick) throws IOException {
    long last = receipts();
    String done =
        done(planId, last + 1, posted())
            .replace("\"finished_tick\":1728003", "\"finished_tick\":" + finishedTick);
    try (var mod = mod()) {
      mod.on("POST /v1/transactions", reply(202, done));
      var rolled = against("rollback", "r-%012d".formatted(last));
      assertEquals(0, rolled.status(), rolled::printed);
    }
  }

  /// Plans on the snapshot. Returns the plan's name.
  String planned(String snapshot) throws IOException {
    var command = stored(snapshot, "--json", "plan");
    var run = CaseFiles.run(command, root);
    assertEquals(0, run.status(), run::printed);
    return JSON.readTree(run.out().lines().toList().getLast()).path("plan_id").asString();
  }

  ScriptedMod mod() throws IOException {
    var mod = new ScriptedMod();
    mod.on("GET /v1/info", reply(200, info()));
    mod.on("GET /v1/registry", reply(200, registryDump()));
    Files.writeString(
        root.resolve("servers.json"),
        "{\"sandbox\":{\"key\":\"sandbox-key\",\"port\":"
            + mod.port()
            + ",\"sandbox\":true,\"sites\":[\""
            + JsonPaths.inString(root.toString())
            + "\"]}}");
    return mod;
  }

  /// Runs a command against the sandbox that `servers.json` names, which is the last mod made.
  CaseFiles.Run against(String command, String argument) throws IOException {
    return CaseFiles.run(
        List.of("--json", command, argument, "--server", "sandbox", "--servers", "servers.json"),
        root);
  }

  long receipts() throws IOException {
    Path receipts = root.resolve(world() ? ".ae-world/history/entries" : "receipts");
    if (!Files.isDirectory(receipts)) return 0;
    try (var listed = Files.list(receipts)) {
      return listed.count();
    }
  }

  /// Resolve the retained transaction body under the selected store.
  Path receipt(long id) {
    Path entries = root.resolve(world() ? ".ae-world/history/entries" : "receipts");
    return entries.resolve("r-%012d/receipt.json".formatted(id));
  }

  private static String posted() {
    return ScriptedMod.LAST_POSTED;
  }

  private static ScriptedMod.Reply reply(int status, String body) {
    return new ScriptedMod.Reply(status, body);
  }

  private static String info() throws IOException {
    return Files.readString(PendingSolveSite.FIXTURES.resolve("streamed-fetch/info/response.json"));
  }

  private String registryDump() throws IOException {
    return Files.readString(store().resolve("registry/" + registry + ".json"));
  }

  /// The state of a transaction that wrote the plan's cells, under the key of the receipt of that
  /// number, answering the request of that fingerprint.
  private String done(String planId, long receipt, String request) throws IOException {
    return done(planId, receipt, request, written(planId));
  }

  /// The same, of a transaction of that many cells.
  static String done(String planId, long receipt, String request, long cells) {
    String key = "%s:r-%012d".formatted(planId, receipt);
    return "{\"cells\":%d,\"finished_tick\":1728003,\"id\":\"tx-%s\",\"key\":\"%s\",\"request\":\"%s\",\"state\":\"done\",\"written\":%d}"
        .formatted(cells, sha256(key), key, request, cells);
  }

  /// The state of a transaction that failed and put its cells back, but for the skipped ones.
  static String failed(String planId, long receipt, String request, long cells, String skipped) {
    String key = "%s:r-%012d".formatted(planId, receipt);
    return ("{\"cells\":%d,\"failure\":{\"code\":\"expectation_failed\",\"message\":\"A cell does not"
            + " hold the content the transaction expects.\",\"places\":[{\"cell\":[0,64,0]}],"
            + "\"unlisted\":0},\"finished_tick\":1728003,\"id\":\"tx-%s\",\"key\":\"%s\","
            + "\"request\":\"%s\",\"skipped\":%s,\"state\":\"failed\",\"written\":0}")
        .formatted(cells, sha256(key), key, request, skipped);
  }

  /// The count of the cells that the stored plan writes, a cleared cell among them, which a plan
  /// that only releases has none of.
  private long written(String planId) throws IOException {
    Path cells = store().resolve("plans/" + planId + "/cells");
    long written = 0;
    if (!Files.isDirectory(cells)) return written;
    try (var listed = Files.list(cells)) {
      for (Path file : listed.sorted().toList()) {
        for (JsonNode cell : JSON.readTree(Files.readString(file))) {
          String kind = cell.path("kind").asString();
          if (kind.equals("write") || kind.equals("clear")) written++;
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
  private static void installComponent(Path store, Path lock) throws IOException {
    String descriptor =
        "{\"id\":\"fixture.builders\",\"api\":\"0.5.15\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.builders.engine.Entry\",\"authoring\":{\"api\":\"0.2.14\","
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

    Path components = Files.createDirectories(store.resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        lock,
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

    static byte[] of(String dimension, long minY, long height, List<Placed> blocks) {
      return of(dimension, minY, height, blocks, 1200, Set.of());
    }

    /// The same, taken at the tick, with each chunk of `unread`, by its x, not generated, so that
    /// the snapshot says nothing of its cells.
    static byte[] of(
        String dimension,
        long minY,
        long height,
        List<Placed> blocks,
        long tick,
        Set<Long> unread) {
      long maxCx = 0;
      for (Placed block : blocks) {
        maxCx = Math.max(maxCx, Math.floorDiv(block.x(), SIDE));
      }

      var chunks = new ArrayList<JsonValue>();
      for (long cx = 0; cx <= maxCx; cx++) {
        chunks.add(unread.contains(cx) ? ungenerated(cx) : chunk(cx, minY, height, blocks));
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
                  new JsonString(dimension),
                  "height",
                  new JsonInteger(height),
                  "min_y",
                  new JsonInteger(minY),
                  "tick",
                  new JsonInteger(tick))));
    }

    private static JsonValue ungenerated(long cx) {
      return object(
          "chunk",
          new JsonArray(List.of(new JsonInteger(cx), new JsonInteger(0))),
          "status",
          new JsonString("ungenerated"));
    }

    /// One chunk, its cells in y, z, x order as runs of an index into its palette and a length. The
    /// palette lists each state where the cells first hold it.
    private static JsonValue chunk(long cx, long minY, long height, List<Placed> blocks) {
      var palette = new ArrayList<JsonValue>();
      var indexes = new LinkedHashMap<JsonValue, Integer>();
      var placed = new LinkedHashMap<Long, JsonValue>();
      JsonValue air = state(new Placed(0, 0, 0, "minecraft:air", Map.of()));
      for (Placed block : blocks) {
        if (Math.floorDiv(block.x(), SIDE) != cx) continue;
        long at = ((block.y() - minY) * SIDE + block.z()) * SIDE + Math.floorMod(block.x(), SIDE);
        placed.put(at, state(block));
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

    private static JsonValue state(Placed block) {
      var values = new LinkedHashMap<String, JsonValue>();
      block.properties().forEach((name, value) -> values.put(name, new JsonString(value)));
      var state = new LinkedHashMap<String, JsonValue>();
      state.put("block", new JsonString(block.block()));
      block.payload().ifPresent(bytes -> state.put("payload", new JsonString(bytes)));
      state.put("properties", new JsonObject(values));
      return new JsonObject(state);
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
