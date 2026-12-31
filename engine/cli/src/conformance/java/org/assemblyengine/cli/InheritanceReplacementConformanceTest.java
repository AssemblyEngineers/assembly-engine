package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Replaces only the registered binding, then checks both readers through the actual commands.
class InheritanceReplacementConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final List<String> READERS = List.of("a", "b");

  @TempDir Path temporary;
  private Path site;
  private String snapshot;

  @Test
  void aBuiltSiteRefreshesOnceWithoutWritingOrClearingAnyBlock() throws Exception {
    site = Files.createDirectory(temporary.resolve("built")).toRealPath();
    FreshSolvesConformanceTest.prepare(site);
    FreshSolvesConformanceTest.install(site, "Built", "Entry");
    var builder = new BuilderSite(site);
    builder.design("trace a {}", "settings style { small = 3 large = 17 }");
    snapshot = builder.snapshot(List.of());
    accept(stale(), List.of("a"));
    assertEquals(1, builder.writes(snapshot));
    builder.build(snapshot);
    var stone = new BuilderSite.Placed(3, 64, 0, "minecraft:stone", Map.of());
    snapshot = builder.snapshot(List.of(stone));
    assertEquals(0, builder.writes(snapshot));

    // Reconstruct the version 1 answer of the earlier writer by omitting only its new evidence.
    // The completed apply, receipt and ownership index remain in place throughout the upgrade.
    byte[] original = saved("a");
    FreshSolvesConformanceTest.removeObservation(answer("a"), "inheritance");
    WorldSolverFixture.bind(site, "a", "answer");
    byte[] legacy = saved("a");
    assertFalse(context(legacy).has("inheritance"));
    var fixed = inputs();
    assertTrue(fixed.containsKey(".ae-world/history/entries/r-000000000001/receipt.json"));
    assertTrue(fixed.containsKey(".ae-world/ownership/manifest.json"));
    assertEquals(List.of("bay.a"), builder.stale(snapshot));
    accept(stale(), List.of("a"));
    byte[] refreshed = saved("a");
    assertEquals(Engine.solvedPayload(legacy, "answer"), Engine.solvedPayload(refreshed, "answer"));
    assertSource(refreshed, "small", 3);
    assertArrayEquals(original, refreshed);
    assertTrue(stale().isEmpty());
    assertEquals("finished", builder.plan(snapshot).path("event").asString());
    assertEquals(0, builder.writes(snapshot));
    CaseFiles.assertSameFiles(fixed, inputs());
  }

  /// The build, design, registration and selected inputs are fixed across both stale runs.
  private Map<String, byte[]> inputs() throws IOException {
    var inputs = CaseFiles.read(site);
    inputs
        .keySet()
        .removeIf(path ->
            path.startsWith(".ae-world/jobs/")
                || path.startsWith(".ae-world/plans/")
                || path.equals(StaleBindings.TABLE)
                || path.equals("bay/data/solved/a.answer"));
    return inputs;
  }

  @Test
  void writtenSettingsRedirectBothReaders() throws Exception {
    redirect("redirect-written", 17);
  }

  @Test
  void registeredDefaultsRedirectBothReaders() throws Exception {
    redirect("redirect-default", 17);
  }

  @Test
  void equalValuesStillChangeTheSourceOfBothAnswers() throws Exception {
    redirect("redirect-equal", 3);
  }

  /// A written member wins. Changing an unused binding leaves both the retained and the fresh files
  /// byte-identical, including the peer's observation.
  @Test
  void writtenWidthsNeedNoInheritanceEvidence() throws Exception {
    prepare("redirect-overrides");
    assertState(SolveState.CURRENT);
    for (String name : READERS) {
      byte[] before = saved(name);
      assertFalse(context(before).has("inheritance"));
      assertArrayEquals(before, explicit(name));
    }
    assertTrue(stale().isEmpty());
  }

  /// With a written setting the old envelope has no trace of which declaration used it.
  @Test
  void aLegacyOmissionIsRepairedOnce() throws Exception {
    prepare("unchanged");
    for (String name : READERS) {
      FreshSolvesConformanceTest.removeObservation(answer(name), "inheritance");
      WorldSolverFixture.bind(site, name, "answer");
    }
    assertState(SolveState.STALE);
    accept(stale());
    assertState(SolveState.CURRENT);
    assertTrue(stale().isEmpty());
    for (String name : READERS) assertSource(saved(name), "small", 3);
  }

  /// A scope may expose an omitted member even when the solver never reads it. An unrelated element
  /// with the same omission contributes nothing until a peer query returns it.
  @Test
  void directAndPeerViewsExpandEligibilityOnlyWhenInScope() throws Exception {
    prepare("absent");
    Files.writeString(
        site.resolve("bay/traces.ae"),
        "trace a {}\ntrace b { width = 8 neighbor = a }\ntrace c { width = 9 }\n");
    var checkpoint = WorkerListFixtures.checkpoint(site, StaleRun.inputs(site));
    var solver = new Name("trace");
    var named =
        (WorkerSolve.Selection.Ready)
            WorkerSolve.select(checkpoint, "fixture.fresh", solver, "bay.b");
    var other =
        (WorkerSolve.Selection.Ready)
            WorkerSolve.select(checkpoint, "fixture.fresh", solver, "bay.c");
    var answer = new Name("answer");
    var reader = named.solve().problem();
    var unrelated = other.solve().problem();
    assertEquals("[]", JSON.readTree(reader.context(answer)).path("inheritance").toString());
    assertFalse(JSON.readTree(unrelated.context(answer)).has("inheritance"));
    var width = Member.optional(new Name("width"), Member.Type.INTEGER);
    assertEquals(3, reader.named(new Name("a")).integerOrSetting(width));
    assertSource(Engine.solvedEnvelope(reader.context(answer), new byte[0]), "small", 3);
    var peers = unrelated.peers(solver);
    assertEquals("[]", JSON.readTree(unrelated.context(answer)).path("inheritance").toString());
    assertEquals(3, peers.getFirst().integerOrSetting(width));
    assertSource(Engine.solvedEnvelope(unrelated.context(answer), new byte[0]), "small", 3);
  }

  /// Replaying through the editor without a snapshot must give the same state as planning.
  private void assertState(SolveState expected) throws Exception {
    var engine = WorldSolverFixture.jobs(site).engine();
    for (var input : List.of(EditorInputs.NONE, StaleRun.inputs(site))) {
      var result = engine.compileForEditor(input, Map.of());
      var elements = result.bound().orElseThrow().elements();
      assertEquals(
          READERS,
          elements.stream()
              .map(element -> SolveStaleConformanceTest.local(element.name()))
              .sorted()
              .toList());
      for (var element : elements) {
        assertEquals(expected, element.solved().get("answer"), element.name());
      }
    }
    var events = command(expected == SolveState.STALE ? 1 : 0, "plan");
    assertEquals(
        expected == SolveState.STALE ? "refused" : "finished",
        events.getLast().path("event").asString());
    var findings = new ArrayList<String>();
    for (var finding : events.getLast().path("findings")) {
      if (finding.path("code").asString().equals("AE3005"))
        findings.add(
            finding.path("cause").asString()
                + " "
                + SolveStaleConformanceTest.local(finding.path("name").asString()));
    }
    assertEquals(
        expected == SolveState.CURRENT ? List.of() : List.of("stale a", "stale b"),
        findings.stream().sorted().toList());
  }

  /// Even when the payload is unchanged, the recorded source changes from small to large.
  private void redirect(String fixture, int value) throws Exception {
    prepare(fixture);
    assertState(SolveState.STALE);
    var offers = stale();
    assertEquals(READERS, offers.stream().map(StaleAcceptance.Offer::element).toList());
    for (var offer : offers) {
      String name = offer.element();
      byte[] before = saved(name);
      byte[] after = staged(offer.result());
      assertSource(before, "small", 3);
      assertSource(after, "large", value);
      assertArrayEquals(explicit(name), after, name);
      var oldPayload = Engine.solvedPayload(before, "answer");
      var newPayload = Engine.solvedPayload(after, "answer");
      assertEquals(oldPayload.slice(0, 32), newPayload.slice(0, 32), name);
      assertEquals(value, newPayload.getLong(32), name);
      assertEquals(value == 3, oldPayload.equals(newPayload), name);
      assertArrayEquals(before, saved(name), "solving alone cannot accept a file");
    }
    accept(offers);
    assertState(SolveState.CURRENT);
    for (String name : READERS) assertEquals(value, FreshSolvesConformanceTest.width(site, name));
    assertTrue(stale().isEmpty());
  }

  private static void assertSource(byte[] bytes, String setting, int value) {
    var field = context(bytes).path("inheritance");
    assertEquals(
        JSON.readTree(
            """
            [[["a","width"],"INTEGER",["fixture.fresh","style","%s"],%d]]
            """
                .formatted(setting, value)),
        field);
  }

  /// The context length gives the exact end of the canonical header.
  private static JsonNode context(byte[] bytes) {
    var buffer = ByteBuffer.wrap(bytes);
    byte[] context = new byte[buffer.getInt(9)];
    buffer.get(13, context);
    return JSON.readTree(context);
  }

  private void prepare(String name) throws IOException {
    site = Files.createDirectory(temporary.resolve(name)).toRealPath();
    snapshot = FreshSolvesConformanceTest.prepare(site);
    FreshSolvesConformanceTest.settings(site, snapshot, name);
  }

  private Path answer(String name) {
    return site.resolve("bay/data/solved/" + name + ".answer");
  }

  private byte[] saved(String name) throws IOException {
    return Files.readAllBytes(answer(name));
  }

  private List<JsonNode> command(String... words) {
    return command(0, words);
  }

  private List<JsonNode> command(int status, String... words) {
    var args = new ArrayList<>(List.of("--json"));
    args.addAll(List.of(words));
    args.addAll(List.of("--assembly", "bay"));
    args.addAll(List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY));
    var run = CaseFiles.run(args, site);
    assertEquals(status, run.status(), run::printed);
    return run.out().lines().map(JSON::readTree).toList();
  }

  private byte[] explicit(String name) throws IOException {
    var events = command("solve", name, "--component", "fixture.fresh", "--solver", "trace");
    return staged(events.getLast().path("result"));
  }

  private static byte[] staged(JsonNode result) throws IOException {
    assertEquals("done", result.path("outcome").asString());
    var change = result.path("edit").path("documentChanges").get(0);
    return Files.readAllBytes(Path.of(URI.create(change.path("oldUri").asString())));
  }

  /// Check actual start events as well as the job order in the review.
  private List<StaleAcceptance.Offer> stale() {
    var events = command("solve", "--stale");
    var jobs =
        events.stream().filter(event -> event.path("event").asString().equals("job")).toList();
    var review = events.getLast().path("review");
    assertEquals(jobs.size(), review.size());
    var offers = new ArrayList<StaleAcceptance.Offer>();
    for (int i = 0; i < jobs.size(); i++) {
      assertEquals(jobs.get(i).path("job"), review.get(i).path("job"));
      offers.add(
          new StaleAcceptance.Offer(
              SolveStaleConformanceTest.local(jobs.get(i).path("element").asString()),
              review.get(i)));
    }
    return offers;
  }

  private void accept(List<StaleAcceptance.Offer> offers) throws IOException {
    accept(offers, READERS);
  }

  private void accept(List<StaleAcceptance.Offer> offers, List<String> expected)
      throws IOException {
    assertEquals(expected, offers.stream().map(StaleAcceptance.Offer::element).toList());
    var review = StaleAcceptance.WorldReview.read(site, offers);
    var selectors = List.of("--snapshot", snapshot, "--registry", PendingSolveSite.REGISTRY);
    assertEquals(Optional.empty(), review.check(selectors));
    review.commit(selectors);
  }
}
