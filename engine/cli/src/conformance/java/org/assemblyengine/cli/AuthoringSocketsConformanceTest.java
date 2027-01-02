package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.apply.ScriptedMod;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.engine.command.Verification;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Real component jars open the same socket with unrelated interfaces in two loaders.
class AuthoringSocketsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String OWNER = "sample.music";
  private static final String PROVIDER = "sample.voices";
  private static final String LEVEL = "0.2.23";
  private static final Name SOLVER = new Name("tune");
  private static final String MISSING =
      "sample.voices offers soft to sample.music's tone socket in the Engine, but not in its authoring part.";
  private final Map<String, String> locked = new TreeMap<>();
  @TempDir Path site;

  @Test
  void theSolverUsesTheOfferAndTheLowererPlacesItsCell() throws Exception {
    install(PROVIDER, "Music", "Voices");
    accept();
    var plan = plan();
    try (var files = Files.list(site.resolve(plan.path()).resolve("cells"))) {
      var cells = JSON.readTree(Files.readAllBytes(files.findFirst().orElseThrow()));
      assertEquals(1, cells.size());
      assertEquals(5, cells.get(0).path("at").get(0).asInt());
    }
  }

  @Test
  void anOfferBeforeItsOpenerSurvivesCheckpointRestorationAndAChangedLock() throws Exception {
    install("sample.alpha", "Music", "Voices");
    var saved = checkpoint();
    var decoded = (ReadResult.Accepted) CanonicalJson.read(CanonicalJson.write(saved));
    var restored = (JsonObject) decoded.value();
    var facts = delivery(restored).sockets().openings().orElseThrow();
    assertEquals(
        List.of("empty", "engine", "tone"),
        facts.stream().map(fact -> fact.name().text()).toList());
    assertTrue(facts.getFirst().providers().isEmpty());
    assertEquals(Map.of(new Name("soft"), "sample.alpha"), facts.getLast().providers());
    var worker = new WorkerLists(new Engine(WorldLayout.open(site)));
    assertEquals(1, worker.entries(delivery(restored), "jobs").elements().size());
    var original = worker.catalog(delivery(restored)).orElseThrow();
    provider("sample.alpha", "Voices$Silent", LEVEL, OWNER);
    var changed = checkpoint();
    assertTrue(worker.catalog(delivery(changed)).isEmpty());
    var reloaded = worker.catalog(delivery(restored)).orElseThrow();
    assertNotSame(original, reloaded);
    Files.delete(site.resolve("world.lock"));
    assertInstanceOf(
        WorkerSolve.Selection.Ready.class, WorkerSolve.select(restored, OWNER, SOLVER, "bay.note"));
    var legacy = withSockets(restored, null);
    assertInstanceOf(
        WorkerSolve.Selection.Ready.class, WorkerSolve.select(legacy, OWNER, SOLVER, "bay.note"));
    assertTrue(worker.catalog(delivery(legacy)).isPresent());
    var empty = withSockets(restored, new JsonArray(List.of()));
    assertTrue(WorkerSolve.validate(empty).isEmpty());
    assertTrue(worker.catalog(delivery(empty)).isPresent());
    assertNotSame(reloaded, worker.catalog(delivery(restored)).orElseThrow());
  }

  @Test
  void discoveryReadsTheExactJarsOfAnOlderCheckpointWithoutLibraryCaptures() throws Exception {
    var plain = PendingSolveSite.install(site.resolve("plain"), PendingSolveSite.CASES.get("ready"));
    var legacy = withoutSocketAndLibraryCaptures(checkpoint(plain.root()));
    var worker = new WorkerLists(new Engine(WorldLayout.open(plain.root())));
    Files.delete(plain.root().resolve("world.lock"));
    assertEquals(1, worker.entries(delivery(legacy), "jobs").elements().size());
  }

  @Test
  void discoveryRefusesSocketsWhenAnOlderCheckpointCannotSupplyTheComparison() throws Exception {
    install(PROVIDER, "Music", "Voices");
    var legacy = withoutSocketAndLibraryCaptures(checkpoint());
    var worker = new WorkerLists(new Engine(WorldLayout.open(site)));
    assertTrue(worker.catalog(delivery(legacy)).isEmpty());
  }

  /// Keep the exact component archives and the metadata, omitting both later capture fields.
  private static JsonObject withoutSocketAndLibraryCaptures(JsonObject saved) {
    var fields = new TreeMap<>(withSockets(saved, null).members());
    var load = new TreeMap<>(((JsonObject) fields.get("registeredLoad")).members());
    load.remove("libraries");
    fields.put("registeredLoad", new JsonObject(load));
    return new JsonObject(fields);
  }

  /// Write a legacy capture or replace its retained openings without touching the archives.
  private static JsonObject withSockets(JsonObject saved, @Nullable JsonArray sockets) {
    var fields = new TreeMap<>(saved.members());
    var metadata = new TreeMap<>(((JsonObject) fields.get("metadata")).members());
    metadata.remove("sockets");
    if (sockets != null) metadata.put("sockets", sockets);
    fields.put("metadata", new JsonObject(metadata));
    return new JsonObject(fields);
  }

  @Test
  void aMissingCheckedExceptionRefusesTheEntireCatalogAtTheInterfaceOwnersJar() throws Exception {
    install(PROVIDER, "Music$Broken", "Voices$Broken");
    var run = solve();
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("AE8022"), run::printed);
    assertTrue(run.printed().contains("socket_type"), run::printed);
    assertTrue(run.printed().contains(locked.get(OWNER).substring(7) + ".jar"), run::printed);
    assertTrue(run.printed().contains("Music$BrokenVoice"), run::printed);
    assertTrue(run.printed().contains("loud"), run::printed);
    assertTrue(run.printed().contains(PROVIDER), run::printed);
    var worker = new WorkerLists(new Engine(WorldLayout.open(site)));
    assertTrue(worker.catalog(delivery(checkpoint())).isEmpty());
  }

  @Test
  void eachEntryPointNamesTheMissingOfferOnceAtItsProvider() throws Exception {
    install(PROVIDER, "Music", "Voices$Silent");
    assertRefused(solve(), MISSING);
    assertRefused(run("--stale"), MISSING);
    try (var session = PendingSolveSession.start(site, stored(), site.resolve("serve.stderr"))) {
      session.status();
      var result =
          session.reply("ae/job/pending", JSON.getNodeFactory().missingNode()).path("result");
      assertTrue(result.path("pending").get(0).path("solver").isMissingNode());
      assertFinding(result.path("refused"), MISSING);
      session.shutdown();
    }
  }

  @Test
  void anAuthoringOnlyOfferNamesTheMissingEngineSide() throws Exception {
    install(PROVIDER, "Music", "Voices$Extra");
    assertRefused(
        solve(),
        "sample.voices offers clear to sample.music's tone socket in its authoring part, but not in the Engine.");
  }

  @Test
  void aDifferentProviderIsOneConflictWithBothSidesNamed() throws Exception {
    install(PROVIDER, "Music$Own", "Voices$Silent");
    assertRefused(
        solve(),
        "sample.voices offers soft to sample.music's tone socket in the Engine, but sample.music offers it in its authoring part.");
  }

  @Test
  void aCaughtEarlyReadStillRefusesTheWholeCatalog() throws Exception {
    install(PROVIDER, "Music$Early", "Voices");
    var run = solve();
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("socket_early"), run::printed);
  }

  @Test
  void addingTheJarsChecksTheirLevelsWithoutReadingTheOffers() throws IOException {
    install(PROVIDER, "Music$Early", "Voices");
    var store = site.resolve(".ae-world/components");
    Files.move(store.resolve(locked.get(OWNER).substring(7) + ".jar"), site.resolve("music.jar"));
    Files.move(
        store.resolve(locked.get(PROVIDER).substring(7) + ".jar"), site.resolve("voices.jar"));
    Files.writeString(site.resolve("world.lock"), "{\"components\":{},\"libraries\":{}}");
    var run =
        CaseFiles.run(
            List.of("component", "add", "--file", "music.jar", "--file", "voices.jar"), site);
    assertEquals(0, run.status(), run::printed);
    assertTrue(solve().printed().contains("socket_early"));
  }

  @Test
  void aProviderMustClaimTheLevelItUses() throws Exception {
    install(PROVIDER, "Music", "Voices");
    provider(PROVIDER, "Voices", "0.2.22", OWNER);
    var run = solve();
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("0.2.23"), run::printed);
    assertTrue(run.printed().contains(PROVIDER), run::printed);
  }

  @Test
  void theEngineProviderMayHaveNoAuthoringPart() throws IOException {
    install(PROVIDER, "Music", "Voices");
    component(
        PROVIDER, "fixture.tones.voices.engine.Voices", List.of(), List.of(), OWNER, "", "", "");
    assertRefused(solve(), MISSING);
  }

  @Test
  void aTransitiveExportDoesNotAuthorizeAnOffer() throws Exception {
    install(PROVIDER, "Music", "Voices");
    component(
        "sample.bridge", "fixture.newer.engine.Entry", List.of(), List.of(), OWNER, "", "", "");
    component(
        "sample.echo",
        "fixture.tones.echo.Entry",
        List.of(),
        List.of(),
        "sample.bridge",
        "echo.tools.Echo",
        LEVEL,
        "");
    // The Engine provider has a direct requirement. Only the authoring offer is indirect.
    var run = solve();
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("sample.echo"), run::printed);
    assertTrue(run.printed().contains("directly"), run::printed);
    assertTrue(run.printed().contains("AE8022"), run::printed);
  }

  @Test
  void anAuthoringMismatchLeavesTheSolvedDesignPlannableAndThePlanExecutable() throws Exception {
    install(PROVIDER, "Music", "Voices");
    accept();
    var before = plan();
    provider(PROVIDER, "Voices$Silent", LEVEL, OWNER);
    assertRefused(solve(), MISSING);
    assertEquals(before.planId(), plan().planId());
    // With the jars gone, none of the three commands can even construct a part.
    Files.writeString(site.resolve("world.lock"), "{\"components\":{},\"libraries\":{}}");
    try (var jars = Files.list(site.resolve(".ae-world/components"))) {
      for (var jar : jars.toList()) Files.delete(jar);
    }
    var engine = new Engine(WorldLayout.open(site));
    var plan = new DigestPrefix(before.planId().substring(2));
    String receipt = "r-000000000001";
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, before.planId() + ":" + receipt, 1201);
      var applied = engine.apply(plan, "servers.json", "sandbox", ApplyMode.APPLY, _ -> {});
      assertInstanceOf(ApplyOutcome.Applied.class, applied, applied::toString);
    }
    var checked = engine.check(receipt, landed());
    assertInstanceOf(Verification.Landed.class, checked, checked::toString);
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      serve(sandbox, live, before.planId() + ":r-000000000002", 1203);
      var rolled = engine.rollBack(receipt, "servers.json", "sandbox");
      assertInstanceOf(RollbackOutcome.RolledBack.class, rolled, rolled::toString);
    }
  }

  /// The second snapshot holds the original stone at X 3 and the offered stone at X 5.
  private DigestPrefix landed() throws IOException {
    var snapshots = site.resolve(".ae-world/snapshots");
    var initial =
        snapshots.resolve(StaleRun.inputs(site).snapshot().orElseThrow().digits() + ".json");
    var bytes =
        Files.readString(initial)
            .replace("0,3,1,1,0,4092", "0,3,1,1,0,1,1,1,0,4090")
            .replace("\"tick\":1200", "\"tick\":1202")
            .getBytes(StandardCharsets.UTF_8);
    var digest = Fingerprint.of(bytes).digits();
    Files.write(snapshots.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  /// Two loopback mods agree on their settings. Only the sandbox accepts a transaction.
  private void serve(ScriptedMod sandbox, ScriptedMod live, String key, int tick)
      throws IOException {
    Files.writeString(
        site.resolve("servers.json"),
        """
        {"live":{"key":"live-key","port":%d,"sandbox":false,"sites":[%s]},
        "sandbox":{"key":"sandbox-key","port":%d,"sandbox":true,"sites":[%s]}}
        """
            .formatted(
                live.port(),
                JSON.writeValueAsString(site.toString()),
                sandbox.port(),
                JSON.writeValueAsString(site.toString())));
    var info =
        new ScriptedMod.Reply(
            200,
            """
            {"dimensions":[{"height":384,"id":"minecraft:overworld","min_y":-64}],"game":"1.20.1",\
            "mod":"0.1.0","protection_version":2,"protocol":"0.2.0","scratch_box":null,\
            "settings":{"backup_schedule":"daily at 04:00","forceloaded":{},"random_tick_speed":3,\
            "saving":true,"tile_drops":true,"transaction_item_drops":false},"tick":1200}
            """
                .strip());
    live.on("GET /v1/info", info);
    sandbox.on("GET /v1/info", info);
    var dump = site.resolve(".ae-world/registry/" + PendingSolveSite.REGISTRY + ".json");
    sandbox.on("GET /v1/registry", new ScriptedMod.Reply(200, Files.readString(dump)));
    String id = "tx-" + Fingerprint.of(key.getBytes(StandardCharsets.UTF_8)).digits();
    String state =
        """
        {"cells":1,"finished_tick":%d,"id":"%s","key":"%s","request":"%s","state":"done","written":1}
        """
            .formatted(tick, id, key, ScriptedMod.LAST_POSTED)
            .strip();
    sandbox.on("POST /v1/transactions", new ScriptedMod.Reply(202, state));
  }

  private JsonObject checkpoint() throws Exception {
    return checkpoint(site);
  }

  private static JsonObject checkpoint(Path root) throws Exception {
    return StaleRun.compile(root, StaleRun.inputs(root)).checkpoint().orElseThrow();
  }

  /// Use the same fingerprints, uses and kinds as the worker's delivery.
  private static Delivery.Load delivery(JsonObject checkpoint) {
    var binding = ToolBinding.read(checkpoint);
    var load = binding.facts().load().orElseThrow();
    var kinds = binding.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList();
    return new Delivery.Load(load.fingerprints(), load.uses(), kinds, Optional.of(checkpoint));
  }

  /// Plan the current design against the saved snapshot and registry.
  private Planned plan() throws IOException {
    var inputs = StaleRun.inputs(site);
    var outcome =
        new Engine(WorldLayout.open(site))
            .plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
    if (outcome instanceof Outcome.Done(var planned)) return planned;
    throw new AssertionError(outcome);
  }

  /// Commit the solver's proposal through the normal saved-world review.
  private void accept() throws IOException {
    var run = solve();
    assertEquals(0, run.status(), run::printed);
    var result = JSON.readTree(run.out().lines().toList().getLast()).required("result");
    WorldSolverFixture.accept(site, result);
    var answer = Files.readAllBytes(site.resolve("bay/data/solved/note.answer"));
    assertEquals(1, Engine.solvedPayload(answer, "answer").get());
  }

  private CaseFiles.Run solve() throws IOException {
    return run("note", "--component", OWNER, "--solver", "tune");
  }

  /// Select the same stored inputs for a targeted and a stale solve.
  private CaseFiles.Run run(String... target) throws IOException {
    var arguments = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay"));
    arguments.addAll(List.of(target));
    arguments.addAll(stored());
    return CaseFiles.run(arguments, site);
  }

  /// Select the original stone snapshot by its exact fingerprint.
  private List<String> stored() throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot",
        inputs.snapshot().orElseThrow().digits(),
        "--registry",
        PendingSolveSite.REGISTRY);
  }

  /// A refused solve emits its findings with the terminal event.
  private void assertRefused(CaseFiles.Run run, String reason) {
    assertEquals(1, run.status(), run::printed);
    var findings = JSON.createArrayNode();
    run.out().lines().forEach(line -> JSON.readTree(line).path("findings").forEach(findings::add));
    assertFinding(findings, reason);
  }

  /// A mismatch is a single actionable finding at the provider's stored jar.
  private void assertFinding(JsonNode findings, String reason) {
    assertEquals(1, findings.size(), findings::toString);
    var finding = findings.get(0);
    assertEquals("AE8022", finding.path("code").asString());
    assertTrue(finding.toString().contains(locked.get(PROVIDER).substring(7) + ".jar"));
    var message = finding.path("message").asString();
    assertTrue(message.contains(reason), message);
    assertTrue(message.contains("lock"), message);
    assertTrue(message.contains("remove"), message);
  }

  /// Install an opener and a provider whose id determines the registration order.
  private void install(String id, String music, String voices) throws IOException {
    PendingSolveSite.installWorld(site, "\"sample.music\"");
    Files.writeString(site.resolve("bay/notes.ae"), "note note {}\n");
    component(
        OWNER,
        "fixture.tones.engine.Music",
        List.of("fixture.tones.engine.Music$Tone", "fixture.tones.engine.Music$Lower"),
        List.of(
            "fixture.tones.authoring.Music",
            "fixture.tones.authoring.Music$Voice",
            "fixture.tones.authoring.Music$BrokenVoice"),
        "",
        "authoring." + music,
        LEVEL,
        "fixture.tones");
    provider(id, voices, LEVEL, OWNER);
  }

  /// Change just the provider's authoring declaration, keeping its Engine code fixed.
  private void provider(String id, String voices, String level, String requires)
      throws IOException {
    component(
        id,
        "fixture.tones.voices.engine.Voices",
        List.of(),
        List.of("fixture.tones.voices.Voices"),
        requires,
        "voices." + voices,
        level,
        "");
  }

  /// Package one complete component and update its lock entry by the exact archive bytes.
  private void component(
      String id,
      String entry,
      List<String> helpers,
      List<String> extra,
      String requires,
      String authoring,
      String level,
      String exports)
      throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    entries.add(compiled(entry));
    for (var helper : helpers) entries.add(compiled(helper));
    String part = "";
    if (!authoring.isEmpty()) {
      var classes = new ArrayList<FixtureZip.Entry>();
      String tool = "fixture.tones." + authoring;
      classes.add(compiled(tool));
      for (var helper : extra) if (!helper.equals(tool)) classes.add(compiled(helper));
      entries.add(
          new FixtureZip.Entry(
              "META-INF/assembly/authoring.jar", new FixtureZip.Bytes(FixtureZip.write(classes))));
      part =
          """
          ,"authoring":{"api":"%s","entry":"%s","exports":[%s]}
          """
              .formatted(level, tool, quoted(exports.isEmpty() ? "" : exports + ".authoring"));
    }
    var descriptor =
        """
        {"id":"%s","api":"0.5.38","entry":"%s","requires":[%s],"exports":[%s]%s}
        """
            .formatted(
                id,
                entry,
                quoted(requires),
                quoted(exports.isEmpty() ? "" : exports + ".engine"),
                part);
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    var print = Fingerprint.of(jar);
    var directory = Files.createDirectories(site.resolve(".ae-world/components"));
    Files.write(directory.resolve(print.digits() + ".jar"), jar);
    locked.put(id, print.text());
    Files.writeString(
        site.resolve("world.lock"),
        JSON.writeValueAsString(Map.of("components", locked, "libraries", Map.of())));
  }

  private static String quoted(String value) {
    return value.isEmpty() ? "" : "\"" + value + "\"";
  }

  private static FixtureZip.Entry compiled(String type) throws IOException {
    return PendingSolveSite.classEntry(type.replace('.', '/') + ".class");
  }
}
