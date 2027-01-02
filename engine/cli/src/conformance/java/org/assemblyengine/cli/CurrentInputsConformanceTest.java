package org.assemblyengine.cli;

import static org.assemblyengine.cli.SolveGuardConformanceTest.check;
import static org.assemblyengine.cli.SolveGuardConformanceTest.guard;
import static org.assemblyengine.cli.SolveGuardConformanceTest.solve;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Exercises marked digest reads through the packaged worker and the guarded review check.
class CurrentInputsConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COPY = "copy copy { source = guide offset = 0 }\n";
  @TempDir Path site;

  private void lay(String design) throws IOException {
    PendingSolveSite.installWorld(site, "\"test.current\"");
    var jar = LinkSite.install(site, "test.current", "");
    Files.writeString(
        site.resolve("world.lock"),
        "{\"components\":{\"test.current\":\"" + jar.text() + "\"},\"libraries\":{}}");
    Files.writeString(site.resolve("bay/lines.ae"), design);
    side("right");
  }

  private void side(String side) throws IOException {
    Files.writeString(site.resolve("bay/traffic.ae"), "settings traffic { side = " + side + " }\n");
  }

  private JsonNode job(String target) throws IOException {
    return solve(site, target, "--component", "test.current", "--solver", "line").getLast();
  }

  private JsonNode offer(String name) throws IOException {
    var event = job(name);
    assertEquals("finished", event.path("event").asString(), event::toString);
    return event.path("result");
  }

  private void refused(String target, String prerequisite) throws IOException {
    var event = job(target);
    assertEquals("refused", event.path("event").asString(), event::toString);
    assertTrue(event.toString().contains(prerequisite), event::toString);
    assertTrue(event.path("result").isNull(), event::toString);
  }

  /// The fixture accepts only after the real host approves the complete ordered review.
  private void accept(List<JsonNode> offers) throws IOException {
    check(site, offers, JSON.createObjectNode(), true);
    offers.forEach(SolveGuardConformanceTest::guard);
    var set = offers.stream().map(WorldSolverFixture::offer).toList();
    StaleAcceptance.WorldReview.read(site, set).commit();
  }

  private JsonNode batch(List<String> starts, List<String> pending) throws IOException {
    var events = solve(site, "--stale");
    var result = events.getLast();
    assertEquals("finished", result.path("event").asString(), result::toString);
    var jobs =
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList();
    assertEquals(starts, jobs);
    assertEquals(
        pending,
        result
            .path("pending")
            .valueStream()
            .map(JsonNode::asString)
            .map(SolveStaleConformanceTest::local)
            .toList());
    var offers = result.path("review").valueStream().toList();
    assertEquals(starts.size(), offers.size());
    if (!offers.isEmpty()) accept(offers);
    return result;
  }

  private byte[] file(String name) throws IOException {
    return Files.readAllBytes(site.resolve("bay/data/solved/" + name + ".line"));
  }

  private static ObjectNode startCopy() {
    var params = JSON.createObjectNode().put("component", "test.current").put("solver", "line");
    params
        .putObject("target")
        .put("path", "bay/lines.ae")
        .putObject("start")
        .put("line", 1)
        .put("character", 0);
    return params;
  }

  @Test
  void firstAdditionsLeaveNewFollowersPendingAndSettleWithoutRepeatingEdits() throws IOException {
    lay("guide source {}\nplan planner { source = source offset = 1 }\n");
    side("left");
    batch(List.of("source", "planner"), List.of("a", "b", "planner", "source"));
    var design = Files.readString(site.resolve("bay/lines.ae"));
    batch(List.of("source", "planner", "a", "b"), List.of());
    assertEquals(design, Files.readString(site.resolve("bay/lines.ae")));
  }

  @Test
  void changingOwnershipAloneInvalidatesTheNamedAnswer(@TempDir Path other) throws IOException {
    var built = BuilderSite.installWorld(other);
    built.design("lamps base { box = { min = [3, 64, 0] max = [3, 64, 0] } }");
    built.build(built.snapshot(List.of()));
    lay("guide guide {}\n" + COPY + "marker base {}\n");
    var snapshot = LinkSite.inputs(site).snapshot().orElseThrow().digits();
    Files.delete(site.resolve(".ae-world/snapshots/" + snapshot + ".json"));
    new BuilderSite(site)
        .snapshot(
            List.of(new BuilderSite.Placed(3, 64, 0, "minecraft:oak_log", Map.of("axis", "y"))));
    SolveGuardConformanceTest.restoreOwnership(built.root(), site);
    batch(List.of("guide", "copy"), List.of());
    var held = offer("copy");
    SolveGuardConformanceTest.restoreOwnership(site, built.root());
    refused("copy", "guide");
    check(site, List.of(held), JSON.createObjectNode(), false);
  }

  private void requestAddition(String source, String extra, List<String> initial)
      throws IOException {
    lay(
        """
        guide counter {}
        copy request { source = %s offset = 1 }
        plan first { source = request offset = 1 }
        """
                .formatted(source)
            + extra);
    batch(initial, List.of());
    var design = site.resolve("bay/lines.ae");
    Files.writeString(
        design, Files.readString(design).replace(source + " offset = 1", source + " offset = -1"));
  }

  @Test
  void aRequestCanSpoilItsOwnVerifiedPrerequisiteBeforeItsReaderRuns() throws Exception {
    requestAddition("counter", "", List.of("counter", "request", "first"));
    var design = site.resolve("bay/lines.ae");
    var result = batch(List.of("request"), List.of("counter", "first", "request", "second"));
    assertEquals(
        JSON.readTree("[{\"element\":\"bay.first\",\"blockedBy\":\"bay.request\"}]"),
        result.path("deferred"));
    assertTrue(Files.readString(design).contains("plan second"));
    assertFalse(Files.readString(design).contains("offset = -1"));
    batch(List.of("counter", "request", "first", "second"), List.of());
    assertEquals(2, Engine.solvedPayload(file("counter"), "line").get(1));
    batch(List.of(), List.of());
    var inputs = StaleRun.inputs(site);
    assertInstanceOf(
        Outcome.Done.class,
        new Engine(WorldLayout.open(site))
            .plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow()));
  }

  @Test
  void theGuardReplaysTheExactStalePrerequisiteBeyondAMarkedBridge() throws IOException {
    requestAddition(
        "bridge",
        "copy bridge { source = counter offset = 1 }\n",
        List.of("counter", "bridge", "request", "first"));
    var result =
        batch(List.of("request"), List.of("bridge", "counter", "first", "request", "second"));
    assertEquals(
        JSON.readTree("[{\"element\":\"bay.first\",\"blockedBy\":\"bay.request\"}]"),
        result.path("deferred"));
    var job = result.path("review").get(0).path("job").asString();
    var proof =
        JSON.readTree(
            Files.readString(site.resolve(".ae-world/jobs").resolve(job).resolve("evidence.json")));
    var deferred = proof.path("acceptance").path("deferred").get(0);
    assertEquals("bay.counter", deferred.path("blocked").asString());
    batch(List.of("counter", "bridge", "request", "first", "second"), List.of());
    batch(List.of(), List.of());
  }

  @Test
  void aNewlyStalePrerequisiteCannotConcealAnUnrelatedStaleAnswer() throws IOException {
    requestAddition(
        "counter",
        """
        guide other {}
        many many { source = [request, other] offset = 0 }
        """,
        List.of("counter", "other", "request", "first", "many"));
    Files.writeString(site.resolve("bay/markers.ae"), "marker changed {}\n");
    var events = solve(site, "--stale");
    var refusal = events.getLast();
    assertEquals("refused", refusal.path("event").asString(), refusal::toString);
    assertEquals("bay.other", refusal.path("findings").get(0).path("name").asString());
    assertEquals(
        List.of("bay.other", "bay.request"),
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> event.path("element").asString())
            .toList());
    assertTrue(Files.readString(site.resolve("bay/lines.ae")).contains("offset = -1"));
    assertFalse(Files.exists(site.resolve("bay/data/solved/other.note")));
  }

  @Test
  void aListMayBecomeCurrentOnePublisherAtATime() throws IOException {
    lay(
        """
        guide root {}
        plain a { source = root offset = 0 }
        guide z {}
        many many { source = [root, z] offset = 0 }
        """);
    side("left");
    var first = batch(List.of("root", "a", "z"), List.of("a", "many", "root"));
    assertEquals(
        JSON.readTree("[{\"element\":\"bay.many\",\"blockedBy\":\"bay.root\"}]"),
        first.path("deferred"));
    batch(List.of("root", "a", "many"), List.of());
  }

  @Test
  void aDeferredPublisherCannotConcealAMissingIndependentInput() throws IOException {
    lay(
        """
        guide empty {}
        guide root {}
        plain a { source = root offset = 0 }
        copy b { source = root offset = 0 }
        many many { source = [b, empty] offset = 0 }
        """);
    side("left");
    var events = solve(site, "--stale");
    var refused = events.getLast();
    assertEquals("refused", refused.path("event").asString(), refused::toString);
    assertTrue(refused.toString().contains("empty"), refused::toString);
    assertEquals(
        List.of("empty", "root", "a"),
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList());
    assertFalse(Files.exists(site.resolve("bay/data/solved/empty.note")));
  }

  @Test
  void aBatchRefusesAnUndeclaredInputBeforeItsFirstJob() throws IOException {
    lay("marker guide {}\n" + COPY);
    undeclaredInput(List.of());
  }

  @Test
  void aBatchRefusesAnUndeclaredInputWhileCheckingTheStagedPrefix() throws IOException {
    lay("guide alpha {}\nmarker guide {}\n" + COPY);
    undeclaredInput(List.of("alpha"));
  }

  private void undeclaredInput(List<String> starts) throws IOException {
    var events = solve(site, "--stale");
    var refused = events.getLast();
    assertEquals("refused", refused.path("event").asString(), refused::toString);
    var finding = refused.path("findings").get(0);
    assertEquals("bay.copy", finding.path("name").asString());
    assertTrue(
        finding.toString().contains("guide does not declare solved line"), finding::toString);
    assertEquals(
        starts,
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList());
    assertFalse(Files.exists(site.resolve("bay/data/solved/alpha.line")));
  }

  @Test
  void aServedStartNamesThePublisherThatDeclaresNoRequiredMember() throws Exception {
    lay("marker guide {}\n" + COPY);
    try (var session =
        PendingSolveSession.start(site, LinkSite.command(site), site.resolve("err"))) {
      session.status();
      var error = session.reply("ae/job/start", startCopy()).path("error");
      assertTrue(error.toString().contains("guide does not declare solved line"), error::toString);
      session.shutdown();
    }
  }

  @Test
  void aHeldServedJobLosesItsEditWhenTheGuideChanges() throws Exception {
    lay("guide guide {}\n" + COPY + "guide idle {}\n");
    WorldSolverFixture.accept(site, offer("guide"));
    try (var session =
        PendingSolveSession.start(site, LinkSite.command(site), site.resolve("err"))) {
      session.status();
      var job = session.request("ae/job/start", startCopy()).path("job").asString();
      var request = JSON.createObjectNode().put("job", job);
      var result = session.request("ae/job/result", request);
      guard(result);
      check(site, List.of(result), JSON.createObjectNode(), true);
      side("left");
      var changed = session.request("ae/job/result", request);
      assertTrue(changed.path("edit").isNull(), changed::toString);
      check(site, List.of(result), JSON.createObjectNode(), false);
      session.shutdown();
    }
  }

  @Test
  void anEarlierJobThatNeverSuppliedTheRequiredMemberCannotJustifyDeferral() throws IOException {
    lay("guide empty {}\ncopy copy { source = empty offset = 0 }\n");
    var events = solve(site, "--stale");
    var refusal = events.getLast();
    assertEquals("refused", refusal.path("event").asString(), refusal::toString);
    assertTrue(refusal.toString().contains("empty"), refusal::toString);
    assertEquals(
        List.of("empty"),
        events.stream()
            .filter(event -> event.path("event").asString().equals("job"))
            .map(event -> SolveStaleConformanceTest.local(event.path("element").asString()))
            .toList());
    assertFalse(Files.exists(site.resolve("bay/data/solved/empty.note")));
  }

  @Test
  void deferralAloneGuardsTheEarlierOrdinaryJobs() throws IOException {
    lay(
        """
        guide root {}
        plain a { source = root offset = 0 }
        copy b { source = root offset = 0 }
        """);
    batch(List.of("root", "a", "b"), List.of());
    side("left");
    var result = batch(List.of("root", "a"), List.of("a", "b", "root"));
    assertEquals("bay.root", result.path("deferred").get(0).path("blockedBy").asString());
  }

  @Test
  void refusesMissingAndStaleInputsBeforeStartingButKeepsHistoryAndUnmarkedReads()
      throws Exception {
    lay(
        "guide guide {}\n"
            + COPY
            + "plain plain { source = guide offset = 0 }\n"
            + "fallback fallback { offset = 0 }\n");
    refused("copy", "guide");
    refused("fallback", "guide");
    var guide = offer("guide");
    refused("copy", "guide");
    WorldSolverFixture.accept(site, guide);
    var copy = offer("copy");
    guard(copy);
    side("left");
    refused("copy", "guide");
    var plain = offer("plain");
    var proof = site.resolve(".ae-world/jobs").resolve(plain.path("job").asString());
    var facts = JSON.readTree(Files.readString(proof.resolve("evidence.json"))).path("acceptance");
    assertFalse(facts.has("currentInputs"), facts::toString);
    guard(plain);
    var history = offer("guide");
    assertTrue(history.toString().contains("history 0"), history::toString);
    check(site, List.of(copy), JSON.createObjectNode(), false);
    try (var session =
        PendingSolveSession.start(site, LinkSite.command(site), site.resolve("err"))) {
      session.status();
      var reply = session.reply("ae/job/start", startCopy());
      assertTrue(reply.path("error").toString().contains("guide"), reply::toString);
      session.shutdown();
    }
  }

  @Test
  void emptyMarksNeedLoweringOnlyIfAnEditCanIntroduceAPublisher() throws IOException {
    lay("guide guide {}\ncopy copy { offset = 0 }\nmany many { source = [] offset = 0 }\n");
    var engine = WorldSolverFixture.jobs(site).engine();
    var inputs = LinkSite.inputs(site);
    var initial = engine.compileWithProposals(inputs, Map.of(), Map.of());
    var solver = new StaleSchedule.Offered("test.current", "line", Set.of("copy", "many"));
    var waiting =
        new StaleSolve.Waiting(
            initial,
            List.of(
                new StaleSchedule.Step("bay.copy", solver),
                new StaleSchedule.Step("bay.many", solver)));
    assertFalse(waiting.needsLowering(Map.of()));
    assertTrue(waiting.needsLowering(Map.of("bay/lines.ae", COPY)));
    Files.writeString(
        site.resolve("bay/lines.ae"),
        "guide guide {}\n" + COPY + "many many { source = [] offset = 0 }\n");
    var changed = engine.compileWithProposals(inputs, Map.of(), Map.of());
    assertTrue(
        waiting.advance(changed, 0, new CurrentCheck.Proposal("bay.guide", Set.of())).isEmpty());
    assertTrue(waiting.needsLowering(Map.of()));
    assertEquals(
        "bay.guide",
        assertInstanceOf(Finding.Named.class, waiting.check("bay.copy").orElseThrow()).name());
  }

  @Test
  void emptyMarksGuardTheWholeBatchAndAChangedReferenceRefusesIt() throws IOException {
    lay("copy copy { offset = 0 }\nmany many { source = [] offset = 0 }\nguide spare {}\n");
    var result = solve(site, "--stale").getLast();
    assertEquals("finished", result.path("event").asString(), result::toString);
    var offers = result.path("review").valueStream().toList();
    assertEquals(3, offers.size());
    for (var offer : offers) {
      assertEquals(guard(offers.getFirst()).path("fingerprint"), guard(offer).path("fingerprint"));
    }
    for (var offer : offers.subList(0, 2)) {
      var proof =
          site.resolve(".ae-world/jobs")
              .resolve(offer.path("job").asString())
              .resolve("evidence.json");
      assertEquals(
          JSON.readTree("[[\"source\",\"line\",[]]]"),
          JSON.readTree(Files.readString(proof)).path("acceptance").path("currentInputs"));
    }
    check(site, offers, JSON.createObjectNode(), true);
    var path = site.resolve("bay/lines.ae");
    var changed = Files.readString(path).replace("source = []", "source = [spare]");
    Files.writeString(path, changed);
    check(site, offers, JSON.createObjectNode(), false);
    assertEquals(changed, Files.readString(path));
    for (String name : List.of("copy", "many", "spare")) {
      assertFalse(Files.exists(site.resolve("bay/data/solved/" + name + ".line")));
    }
  }

  @Test
  void anOmittedReferenceStaysGuardedInServeAndBecomesStaleWhenNamed() throws Exception {
    lay("guide guide {}\ncopy copy { offset = 0 }\n");
    WorldSolverFixture.accept(site, offer("guide"));
    try (var session =
        PendingSolveSession.start(site, LinkSite.command(site), site.resolve("err"))) {
      session.status();
      var job = session.request("ae/job/start", startCopy()).path("job").asString();
      var result = session.request("ae/job/result", JSON.createObjectNode().put("job", job));
      accept(List.of(result));
      session.shutdown();
    }
    assertEquals(34, Engine.solvedPayload(file("copy"), "line").remaining());
    Files.writeString(site.resolve("bay/lines.ae"), "guide guide {}\n" + COPY);
    var result =
        WorldSolverFixture.jobs(site)
            .engine()
            .compileWithProposals(LinkSite.inputs(site), Map.of(), Map.of());
    assertEquals(
        EditorResult.SolveState.STALE,
        SolveChanges.element(result, "bay.copy").solved().get("line"));
  }

  @Test
  void aMixedBatchChecksTheImplicitPublisherEvenWithEmptyMarks() throws IOException {
    lay("copy copy { offset = 0 }\nfallback fallback { offset = 0 }\nguide guide {}\n");
    refused("fallback", "guide");
    batch(List.of("copy", "guide", "fallback"), List.of());
    assertEquals(34, Engine.solvedPayload(file("copy"), "line").remaining());
    assertEquals(66, Engine.solvedPayload(file("fallback"), "line").remaining());
  }

  @Test
  void checksEveryListEntryAndGuardsAnOmittedOptionalReference() throws IOException {
    lay(
        """
        guide guide {}
        guide spare {}
        many many { source = [guide, spare] offset = 0 }
        copy copy { offset = 0 }
        """);
    var guide = offer("guide");
    WorldSolverFixture.accept(site, guide);
    refused("many", "spare");
    accept(List.of(offer("copy")));
    assertEquals(34, Engine.solvedPayload(file("copy"), "line").remaining());
    batch(List.of("spare", "many"), List.of());
    assertEquals(98, Engine.solvedPayload(file("many"), "line").remaining());
  }

  @Test
  void checksTerrainTransitivelyAndNamesTheFirstFailedPrerequisite() throws IOException {
    lay("guide guide {}\n" + COPY + "copy tip { source = copy offset = 0 }\n");
    batch(List.of("guide", "copy", "tip"), List.of());
    var tip = offer("tip");
    var original = LinkSite.inputs(site).snapshot().orElseThrow().digits();
    Path folder = site.resolve(".ae-world/snapshots");
    Path saved = folder.resolve(original + ".json");
    var changed = Files.readString(saved).replace("[0,3,1,1,0,4092]", "[0,4,1,1,0,4091]");
    Files.delete(saved);
    Files.writeString(
        folder.resolve(
            Fingerprint.of(changed.getBytes(java.nio.charset.StandardCharsets.UTF_8)).digits()
                + ".json"),
        changed);
    refused("tip", "guide");
    var refusal = check(site, List.of(tip), JSON.createObjectNode(), false);
    assertTrue(refusal.toString().contains("guide"), refusal::toString);
  }

  @Test
  void replaysTheResolvedNameEvenWhenTheTwoGuidesAreByteIdentical() throws IOException {
    lay("guide guide {}\nguide spare {}\n" + COPY);
    batch(List.of("guide", "copy", "spare"), List.of());
    assertTrue(java.util.Arrays.equals(file("guide"), file("spare")));
    var path = site.resolve("bay/lines.ae");
    Files.writeString(path, Files.readString(path).replace("source = guide", "source = spare"));
    var result =
        WorldSolverFixture.jobs(site)
            .engine()
            .compileWithProposals(LinkSite.inputs(site), Map.of(), Map.of());
    assertEquals(
        EditorResult.SolveState.STALE,
        SolveChanges.element(result, "bay.copy").solved().get("line"));
  }

  @Test
  void stagedAnswerAndAnIndependentJobSurviveDeferralAndTheNextPassSettles() throws IOException {
    lay(
        """
        guide source {}
        plan owner { source = source offset = 0 }
        copy a { source = owner offset = 0 }
        copy b { source = owner offset = 0 }
        copy tail { source = b offset = 0 }
        """);
    batch(List.of("source", "owner", "a", "b", "tail"), List.of());
    side("left");
    Files.writeString(site.resolve("bay/z.ae"), "guide z {}\n");
    var first =
        batch(List.of("source", "owner", "a", "z"), List.of("a", "b", "owner", "source", "tail"));
    assertEquals(
        List.of("bay.b", "bay.tail"),
        first.path("deferred").valueStream().map(job -> job.path("element").asString()).toList());
    assertEquals("bay.owner", first.path("deferred").get(0).path("blockedBy").asString());
    assertTrue(SolveConformanceTest.eventsSchema().validate(first).isEmpty(), first::toString);
    for (var offer : first.path("review")) {
      var path =
          site.resolve(".ae-world/jobs")
              .resolve(offer.path("job").asString())
              .resolve("review.json");
      var saved = JSON.readTree(Files.readString(path));
      assertEquals(
          JSON.readTree("{\"bay.b\":\"bay.owner\",\"bay.tail\":\"bay.owner\"}"),
          saved.path("deferred"));
    }
    assertEquals(1, Engine.solvedPayload(file("a"), "line").get(1));
    assertEquals(0, Engine.solvedPayload(file("b"), "line").get(1));
    batch(List.of("source", "owner", "a", "b", "tail"), List.of());
    batch(List.of(), List.of());
  }
}
