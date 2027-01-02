package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.ToolBinding;
import org.assemblyengine.workspace.CheckpointCodec;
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
    var restored = CheckpointCodec.write(CheckpointCodec.read(saved));
    var worker = new WorkerLists(new Engine(WorldLayout.open(site)));
    assertEquals(1, worker.entries(delivery(restored), "jobs").elements().size());
    var original = worker.catalog(delivery(restored)).orElseThrow();
    provider("sample.alpha", "Voices$Silent", LEVEL, OWNER);
    var changed = checkpoint();
    assertTrue(worker.catalog(delivery(changed)).isEmpty());
    var reloaded = worker.catalog(delivery(restored)).orElseThrow();
    assertTrue(original != reloaded);
    Files.delete(site.resolve("world.lock"));
    assertInstanceOf(
        WorkerSolve.Selection.Ready.class, WorkerSolve.select(restored, OWNER, SOLVER, "note"));
  }

  @Test
  void eachEntryPointNamesTheMissingOfferOnceAtItsProvider() throws Exception {
    install(PROVIDER, "Music", "Silent");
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
  void aProviderMustClaimTheLevelItUses() throws Exception {
    install(PROVIDER, "Music", "Voices");
    provider(PROVIDER, "Voices", "0.2.22", OWNER);
    var run = solve();
    assertEquals(1, run.status(), run::printed);
    assertTrue(run.printed().contains("0.2.23"), run::printed);
    assertTrue(run.printed().contains(PROVIDER), run::printed);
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
  void anAuthoringMismatchLeavesTheSolvedDesignPlannable() throws Exception {
    install(PROVIDER, "Music", "Voices");
    accept();
    var before = plan();
    provider(PROVIDER, "Voices$Silent", LEVEL, OWNER);
    assertRefused(solve(), MISSING);
    assertEquals(before.planId(), plan().planId());
  }

  private JsonObject checkpoint() throws Exception {
    return StaleRun.compile(site, StaleRun.inputs(site)).checkpoint().orElseThrow();
  }

  private static Delivery.Load delivery(JsonObject checkpoint) {
    var binding = ToolBinding.read(checkpoint);
    var load = binding.facts().load().orElseThrow();
    var kinds = binding.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList();
    return new Delivery.Load(load.fingerprints(), load.uses(), kinds, Optional.of(checkpoint));
  }

  private Planned plan() throws IOException {
    var inputs = StaleRun.inputs(site);
    var outcome =
        new Engine(WorldLayout.open(site))
            .plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
    if (outcome instanceof Outcome.Done(var planned)) return planned;
    throw new AssertionError(outcome);
  }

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

  private CaseFiles.Run run(String... target) throws IOException {
    var arguments = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay"));
    arguments.addAll(List.of(target));
    arguments.addAll(stored());
    return CaseFiles.run(arguments, site);
  }

  private List<String> stored() throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot", inputs.snapshot().orElseThrow().digits(), "--registry", PendingSolveSite.REGISTRY);
  }

  private void assertRefused(CaseFiles.Run run, String reason) {
    assertEquals(1, run.status(), run::printed);
    var findings = JSON.createArrayNode();
    run.out().lines().forEach(line -> JSON.readTree(line).path("findings").forEach(findings::add));
    assertFinding(findings, reason);
  }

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

  private void install(String id, String music, String voices) throws IOException {
    PendingSolveSite.installWorld(site, "\"sample.music\"");
    Files.writeString(site.resolve("bay/notes.ae"), "note note {}\n");
    component(
        OWNER,
        "fixture.tones.engine.Music",
        List.of("fixture.tones.engine.Music$Tone"),
        List.of("fixture.tones.authoring.Music", "fixture.tones.authoring.Music$Voice"),
        "",
        "authoring." + music,
        LEVEL,
        "fixture.tones");
    provider(id, voices, LEVEL, OWNER);
  }

  private void provider(String id, String voices, String level, String requires) throws IOException {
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
      entries.add(new FixtureZip.Entry(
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
                id, entry, quoted(requires), quoted(exports.isEmpty() ? "" : exports + ".engine"), part);
    entries.add(new FixtureZip.Entry(
        "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    var print = Fingerprint.of(jar);
    var directory = Files.createDirectories(site.resolve(".ae-world/components"));
    Files.write(directory.resolve(print.digits() + ".jar"), jar);
    locked.put(id, print.text());
    Files.writeString(
        site.resolve("world.lock"), JSON.writeValueAsString(Map.of("components", locked, "libraries", Map.of())));
  }

  private static String quoted(String value) {
    return value.isEmpty() ? "" : "\"" + value + "\"";
  }

  private static FixtureZip.Entry compiled(String type) throws IOException {
    return PendingSolveSite.classEntry(type.replace('.', '/') + ".class");
  }
}
