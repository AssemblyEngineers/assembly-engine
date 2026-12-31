package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.ToolBinding;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Asks `ae/job/pending` of the site of each stale solve case that says what it answers, through
/// the packaged server, and asks the worker alone for what a session cannot bring about.
class ServePendingConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String PENDING = "ae/job/pending";
  private static final String EXPECTED = "pending.txt";
  private static final int INVALID_PARAMS = -32602;
  private static final int CONTENT_MODIFIED = -32801;
  private static final int BLOCKED_REQUEST = -32803;
  private static final int WAIT_SECONDS = 120;
  private static final int POLL_MILLIS = 10;
  @TempDir Path temp;

  @TestFactory
  Stream<DynamicTest> cases() throws IOException {
    try (var listed = Files.list(StaleCase.ROOT)) {
      return listed
          .filter(directory -> Files.exists(directory.resolve(EXPECTED)))
          .sorted()
          .toList()
          .stream()
          .map(directory ->
              dynamicTest(
                  directory.getFileName().toString(), () -> check(StaleCase.read(directory))));
    }
  }

  private void check(StaleCase c) throws Exception {
    var expected = Files.readAllLines(c.directory().resolve(EXPECTED));
    Path site = SolveStaleConformanceTest.prepare(temp, c, temp.resolve(c.name()));
    if (c.incomplete()) {
      assertEquals(List.of("content_modified"), expected);
      incomplete(site);
      return;
    }

    JsonNode reply;
    try (var session =
        PendingSolveSession.start(site, stored(site), temp.resolve(c.name() + ".stderr"))) {
      session.status();
      var before = SolveStaleConformanceTest.entries(site);
      reply = session.reply(PENDING, none());
      var again = session.reply(PENDING, none());
      assertEquals(before, SolveStaleConformanceTest.entries(site), "a listing writes nothing");
      assertEquals(
          reply.path("result").toString() + reply.path("error"),
          again.path("result").toString() + again.path("error"));
      session.shutdown();
    }

    if (expected.equals(List.of("content_modified"))) {
      assertEquals(CONTENT_MODIFIED, reply.path("error").path("code").asInt(), reply::toString);
      return;
    }
    JsonNode result = valid(reply);
    assertEquals(expected, written(result.path("pending")), reply::toString);
    assertEquals(refusal(c), result.path("refused"), reply::toString);
    if (c.run().contains("exit 0")) assertEquals(jobs(c), elements(result.path("pending")));
  }

  /// The findings the command refuses the case's site with before its first job, for a reason other
  /// than an interruption, as it writes them. The command runs on a site of its own.
  private JsonNode refusal(StaleCase c) throws Exception {
    boolean refuses =
        jobs(c).isEmpty()
            && !c.findings().isEmpty()
            && c.findings().stream().noneMatch(line -> line.split(" ", -1)[1].equals("cancelled"));
    if (!refuses) return JSON.createArrayNode();

    Path site = SolveStaleConformanceTest.prepare(temp, c, temp.resolve(c.name() + "-run"));
    JsonNode findings = findingsOfRun(site);
    var written = new ArrayList<String>();
    for (JsonNode finding : findings) written.add(SolveStaleConformanceTest.written(finding));
    assertEquals(c.findings(), written);
    // The request answers from the checkpoint, which keeps no cells of a finding.
    for (JsonNode finding : findings) ((ObjectNode) finding).remove("cells");
    return findings;
  }

  /// The findings of the event the command ends a run of the site with.
  private static JsonNode findingsOfRun(Path site) throws Exception {
    return findingsOfRun(site, StaleRun.inputs(site));
  }

  /// The findings of the event the command ends a run with, none when it ends without any.
  private static JsonNode findingsOfRun(Path site, EditorInputs inputs) throws Exception {
    var run = StaleRun.run(site, inputs, Rendering.JSON, StaleRun.Interruption.NONE, _ -> {});
    // The command explains each finding. The worker returns the checkpoint's machine fields.
    JsonNode last = JSON.readTree(TerminalAssertions.legacy(run.out()).lines().toList().getLast());
    return last.has("findings") ? last.path("findings") : JSON.createArrayNode();
  }

  private static List<String> jobs(StaleCase c) {
    return c.run().stream()
        .filter(line -> line.startsWith("job "))
        .map(line -> line.split(" ", -1)[1])
        .toList();
  }

  private static List<String> elements(JsonNode pending) {
    var names = new ArrayList<String>();
    for (JsonNode entry : pending)
      names.add(SolveStaleConformanceTest.local(entry.path("element").asString()));
    return names;
  }

  /// The entries as `pending.txt` writes them.
  private static List<String> written(JsonNode pending) {
    if (pending.isNull()) return List.of("null");
    var lines = new ArrayList<String>();
    for (JsonNode entry : pending) {
      lines.add(
          String.join(
              " ",
              SolveStaleConformanceTest.local(entry.path("element").asString()),
              entry.path("kind").asString(),
              entry.has("component") ? entry.path("component").asString() : "-",
              entry.has("solver") ? entry.path("solver").asString() : "-",
              entry.path("finding").path("code").asString(),
              entry.path("finding").path("cause").asString()));
    }
    return lines;
  }

  /// Without both stored files a compile lowers nothing. The binding and the forms still have
  /// findings, and a run refuses for them all the same.
  @Test
  void answersNullAndTheFindingsOfARunWithoutBothStoredFilesSelected() throws Exception {
    for (String name : List.of("chain", "cycle", "outside-bounds")) {
      Path site = prepare(name);
      var both = StaleRun.inputs(site);
      var options = stored(site);
      boolean refuses = !name.equals("chain");
      assertPendingUnknown(
          site, List.of(), new EditorInputs(Optional.empty(), Optional.empty()), refuses);
      assertPendingUnknown(
          site,
          options.subList(0, 2),
          new EditorInputs(both.snapshot(), Optional.empty()),
          refuses);
      assertPendingUnknown(
          site,
          options.subList(2, 4),
          new EditorInputs(Optional.empty(), both.registry()),
          refuses);
    }
  }

  /// Compares the listing of a session with the refusal of a run that selects the same files.
  private void assertPendingUnknown(
      Path site, List<String> selected, EditorInputs inputs, boolean refuses) throws Exception {
    JsonNode refused = findingsOfRun(site, inputs);
    assertEquals(refuses, !refused.isEmpty(), selected::toString);
    Path errors = temp.resolve("unselected.stderr");
    try (var session = PendingSolveSession.start(site, selected, errors)) {
      session.status();
      var before = SolveStaleConformanceTest.entries(site);
      JsonNode result = valid(session.reply(PENDING, none()));
      assertEquals(before, SolveStaleConformanceTest.entries(site));
      assertTrue(result.path("pending").isNull(), () -> selected + " " + result);
      assertEquals(refused, result.path("refused"), selected::toString);
      session.shutdown();
    }
  }

  @Test
  void answersForTheTextOfOpenBuffers() throws Exception {
    Path site = prepare("nothing-pending");
    String design = Files.readString(site.resolve("bay/design.ae"));
    String edited = design.replace("width = 5", "width = 6");
    String uri = site.resolve("bay/design.ae").toUri().toString();

    try (var session =
        PendingSolveSession.start(site, stored(site), temp.resolve("buffer.stderr"))) {
      session.status();
      JsonNode current = valid(session.reply(PENDING, none()));
      assertEquals(List.of(), written(current.path("pending")));

      var before = SolveStaleConformanceTest.entries(site);
      var open = JSON.createObjectNode();
      open.putObject("textDocument")
          .put("uri", uri)
          .put("languageId", "ae")
          .put("version", 1)
          .put("text", edited);
      session.notify("textDocument/didOpen", open);
      session.status();
      JsonNode stale = valid(session.reply(PENDING, none()));
      assertEquals(
          Files.readAllLines(StaleCase.ROOT.resolve("chain").resolve(EXPECTED)).getFirst(),
          written(stale.path("pending")).get(0));
      assertEquals(before, SolveStaleConformanceTest.entries(site));
      assertTrue(!stale.path("snapshot").equals(current.path("snapshot")), stale::toString);

      // A compile that does not bind leaves the snapshot the worker retains.
      var change = JSON.createObjectNode();
      change.putObject("textDocument").put("uri", uri).put("version", 2);
      change.putArray("contentChanges").addObject().put("text", "item {");
      session.notify("textDocument/didChange", change);
      session.status();
      assertEquals(stale, valid(session.reply(PENDING, none())));

      JsonNode named =
          valid(
              session.reply(
                  PENDING,
                  JSON.createObjectNode().put("snapshot", stale.path("snapshot").asString())));
      assertEquals(stale, named);
      var replaced =
          session.reply(
              PENDING,
              JSON.createObjectNode().put("snapshot", current.path("snapshot").asString()));
      assertEquals(CONTENT_MODIFIED, replaced.path("error").path("code").asInt());
      session.shutdown();
    }
  }

  /// A view outside the bounds and protections that share cells stop a compile before it lowers, as
  /// a box outside the bounds does, which the `outside-bounds` case shows.
  @Test
  void answersAFormErrorOfAViewOrProtectionsWithTheFindingsOfARun() throws Exception {
    refusedByForm(
        "AE3480",
        """
        view far {
          look = iso
          box = { min = [0, 64, 0] max = [16, 64, 0] }
        }
        """);
    refusedByForm(
        "AE3002",
        """
        protection one {
          box = { min = [0, 70, 0] max = [1, 70, 0] }
        }

        protection two {
          box = { min = [1, 70, 0] max = [2, 70, 0] }
        }
        """);
  }

  /// Adds blocks the form stage refuses to the `chain` site, and compares the listing with a run.
  private void refusedByForm(String code, String blocks) throws Exception {
    Path site = prepare("chain", code);
    Files.writeString(site.resolve("bay/design.ae"), "\n" + blocks, StandardOpenOption.APPEND);

    try (var session =
        PendingSolveSession.start(site, stored(site), temp.resolve(code + ".stderr"))) {
      session.status();
      JsonNode result = valid(session.reply(PENDING, none()));
      assertTrue(result.path("pending").isNull(), result::toString);
      assertEquals(code, result.path("refused").path(0).path("code").asString(), result::toString);
      assertEquals(findingsOfRun(site), result.path("refused"), result::toString);
      session.shutdown();
    }
  }

  @Test
  void answersWhileAJobRuns() throws Exception {
    Path site = prepare("chain");
    holdJob(site);

    try (var session = PendingSolveSession.start(site, stored(site), temp.resolve("job.stderr"))) {
      session.status();
      JsonNode idle = valid(session.reply(PENDING, none()));

      String job = startHeldJob(session, site);
      var before = SolveStaleConformanceTest.entries(site);
      var named = JSON.createObjectNode().put("job", job);
      // The reply to this comes when the job ends, which it does once cancelled.
      int ended = session.send("ae/job/result", named);
      JsonNode running = valid(session.reply(PENDING, none()));
      assertTrue(!session.replied(ended), "the listing was answered while the job ran");
      assertEquals(before, SolveStaleConformanceTest.entries(site));
      assertEquals(idle, running);

      session.request("ae/job/cancel", named);
      assertEquals("cancelled", session.reply(ended).path("result").path("outcome").asString());
      session.shutdown();
    }
  }

  /// A regular file where the legacy solver stores were fails the check of the stores, which the
  /// worker outlives.
  @Test
  void answersAFileItCannotReadWithAnErrorAndLetsTheJobEnd() throws Exception {
    Path site = prepare("chain");
    holdJob(site);

    try (var session = PendingSolveSession.start(site, stored(site), temp.resolve("io.stderr"))) {
      session.status();
      var named = JSON.createObjectNode().put("job", startHeldJob(session, site));
      int ended = session.send("ae/job/result", named);

      Path stores =
          Files.writeString(Files.createDirectories(site.resolve("bay/.ae")).resolve("stores"), "");
      JsonNode error = session.reply(PENDING, none()).path("error");
      assertEquals(BLOCKED_REQUEST, error.path("code").asInt(), error::toString);
      assertEquals("Listing failed", error.path("message").asString(), error::toString);
      assertEquals("io", error.path("data").path("reason").asString(), error::toString);
      assertTrue(!session.replied(ended), "the job ran on");

      Files.delete(stores);
      valid(session.reply(PENDING, none()));
      session.request("ae/job/cancel", named);
      assertEquals("cancelled", session.reply(ended).path("result").path("outcome").asString());
      session.shutdown();
    }
  }

  /// A listing registers the authoring parts while the job's log is open.
  @Test
  void keepsWhatAListingPrintsOutOfTheRunningJobsLog() throws Exception {
    var chain = StaleCase.read(StaleCase.ROOT.resolve("chain"));
    Path root = temp.resolve("announce");
    StaleCase.install(
        root,
        chain.kinds() + StaleComponents.ANNOUNCE + "\n",
        chain.design(),
        chain.solvers(),
        true,
        List.of(),
        Map.of());
    Path site = root.toRealPath();
    holdJob(site);
    Path errors = temp.resolve("announce.stderr");

    try (var session = PendingSolveSession.start(site, stored(site), errors)) {
      session.status();
      String job = startHeldJob(session, site);
      Path log = site.resolve(".ae-world/jobs").resolve(job).resolve("worker.log");
      String solving = "solving\nsolving on a started thread\n";
      assertEquals(solving, Files.readString(log));

      int before = Files.readString(errors).length();
      valid(session.reply(PENDING, none()));
      assertEquals(solving, Files.readString(log));
      String printed = Files.readString(errors).substring(before);
      assertTrue(printed.contains("registering\n"), printed);
      assertTrue(printed.contains("registering on a started thread\n"), printed);

      session.request("ae/job/cancel", JSON.createObjectNode().put("job", job));
      session.shutdown();
    }
  }

  /// Has the solver of `trunk` wait to be cancelled.
  private static void holdJob(Path site) throws IOException {
    Path control = Files.createDirectories(site.resolve(StaleCase.CONTROL));
    Files.writeString(control.resolve("outcome.trunk"), "cancelled");
  }

  /// Starts the job of `trunk`, waits until its solver waits, and returns the job's id.
  private static String startHeldJob(PendingSolveSession session, Path site) throws Exception {
    var design = Files.readAllLines(site.resolve("bay/design.ae"));
    var start = JSON.createObjectNode().put("component", "test.chain").put("solver", "lay");
    start
        .putObject("target")
        .put("path", "bay/design.ae")
        .putObject("start")
        .put(
            "line",
            design.indexOf(
                design.stream()
                    .filter(line -> line.endsWith(" trunk {"))
                    .findFirst()
                    .orElseThrow()))
        .put("character", 0);
    String directory = session.request("ae/job/start", start).path("directory").asString();
    awaitText(site.resolve(StaleCase.CONTROL).resolve("waiting"));
    return directory.substring(".ae-world/jobs/".length(), directory.length() - 1);
  }

  @Test
  void refusesByTheGuardsOfAStartInTheirOrder() throws Exception {
    Path site = prepare("chain");
    var worker = Captured.compile(site);
    var retained = worker.retained(worker.checkpoint());
    var blocked = new Delivery.Retained(retained.snapshot(), true, retained.load());
    var unbound = new Delivery.Retained(Optional.empty(), false, Optional.empty());
    String snapshot = retained.snapshot().orElseThrow();
    var other = object("snapshot", new JsonString("0".repeat(64)));
    var extra = object("job", new JsonString("x"));

    for (JsonValue params :
        List.of(
            extra,
            object("snapshot", new JsonInteger(1)),
            new JsonArray(List.of()),
            JsonNull.NULL,
            new JsonString(snapshot))) {
      assertError(worker.ask(params, retained), INVALID_PARAMS);
      assertError(worker.ask(params, blocked), INVALID_PARAMS);
    }

    var stopped = worker.ask(other, blocked);
    assertError(stopped, BLOCKED_REQUEST);
    assertEquals(
        object("reason", new JsonString("time_limit")),
        ((JsonObject) Objects.requireNonNull(stopped.members().get("error")))
            .members()
            .get("data"));

    assertError(worker.ask(other, retained), CONTENT_MODIFIED);
    assertError(worker.ask(null, unbound), CONTENT_MODIFIED);

    assertAnswered(worker.ask(null, retained));
    assertAnswered(worker.ask(new JsonObject(Map.of()), retained));
    assertAnswered(worker.ask(object("snapshot", new JsonString(snapshot)), retained));
  }

  private static void assertAnswered(JsonObject answer) {
    assertTrue(answer.members().containsKey("result"), answer.toString());
  }

  @Test
  void answersACaptureThatLacksWhatASolverReadsAsAStartDoes() throws Exception {
    Path site = prepare("chain");
    var worker = Captured.compile(site);

    // A checkpoint written before it retained what its compile found.
    assertError(worker.ask(without(worker.checkpoint(), "blocking")), CONTENT_MODIFIED);
    // A pending element whose named element is not a name.
    assertError(worker.ask(misnamed(worker.checkpoint(), "on")), CONTENT_MODIFIED);
  }

  /// Where a finding stops a run, a capture that lacks material still says so, without the pending
  /// elements.
  @Test
  void answersTheFindingsThatStopARunWhereACaptureLacksWhatASolverReads() throws Exception {
    var worker = Captured.compile(prepare("error"));
    for (JsonObject lacking :
        List.of(without(worker.checkpoint(), "authoring"), misnamed(worker.checkpoint(), "on"))) {
      JsonObject answer = worker.ask(lacking);
      assertAnswered(answer);
      var result = (JsonObject) answer.members().get("result");
      assertEquals(JsonNull.NULL, result.members().get("pending"), answer::toString);
      var refused = (JsonArray) result.members().get("refused");
      assertEquals(3, refused.elements().size(), answer::toString);
    }
  }

  /// The `incomplete` case has a worker find the capture lacking material, which a session's own
  /// capture never does.
  private void incomplete(Path site) throws Exception {
    var worker = Captured.compile(site);
    var before = SolveStaleConformanceTest.entries(site);
    assertError(worker.ask(without(worker.checkpoint(), "authoring")), CONTENT_MODIFIED);
    assertEquals(before, SolveStaleConformanceTest.entries(site));
  }

  /// A site, the checkpoint of its compile and what the front would retain with it.
  private record Captured(Path site, JsonObject checkpoint) {
    static Captured compile(Path site) throws Exception {
      var captured = StaleRun.compile(site, StaleRun.inputs(site));
      return new Captured(site, captured.checkpoint().orElseThrow());
    }

    Delivery.Retained retained(JsonObject contents) {
      var binding = ToolBinding.read(checkpoint);
      var load = binding.facts().load().orElseThrow();
      var held =
          new Delivery.Load(
              load.fingerprints(),
              load.uses(),
              binding.metadata().orElseThrow().kinds().stream().map(Delivery.Kind::of).toList(),
              Optional.of(contents),
              0,
              TransportJobSite.current(site),
              1);
      return new Delivery.Retained(Optional.of(binding.id()), false, Optional.of(held));
    }

    JsonObject ask(JsonObject contents) throws Exception {
      return ask(null, retained(contents));
    }

    /// Hands one request to the worker's jobs and reads the frame it answers with.
    JsonObject ask(@Nullable JsonValue params, Delivery.Retained retained) throws Exception {
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("id", new JsonInteger(1));
      members.put("method", new JsonString(PENDING));
      if (params != null) members.put("params", params);

      var input = new PipedInputStream();
      var output = new ByteArrayOutputStream();
      try (var front = new PipedOutputStream(input);
          var executor = Executors.newSingleThreadExecutor()) {
        var channel = new ChildChannel(input, output);
        var jobs = new WorkerJobs(site, new WorkerTools(site, new WorkerLists(site)), executor);
        jobs.handle(channel, new JsonObject(members), retained);
        JsonObject answer = response(output);
        front.flush();
        channel.close();
        return answer;
      }
    }

    private static JsonObject response(ByteArrayOutputStream output) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
      while (output.size() == 0) pause(deadline);
      while (true) {
        try {
          return JobRecords.message(output.toByteArray(), 1);
        } catch (IOException | AssertionError partial) {
          pause(deadline);
        }
      }
    }
  }

  private static JsonObject without(JsonObject checkpoint, String member) {
    var members = new LinkedHashMap<>(checkpoint.members());
    assertTrue(members.remove(member) != null, member);
    return new JsonObject(members);
  }

  /// The checkpoint with a number where the element's member names another element.
  private static JsonObject misnamed(JsonObject checkpoint, String member) {
    var elements = (JsonArray) checkpoint.members().get("elements");
    var changed =
        elements.elements().stream()
            .map(value -> (JsonObject) value)
            .<JsonValue>map(held ->
                ((JsonObject) held.members().get("members")).members().containsKey(member)
                    ? changed(
                        held,
                        "members",
                        members ->
                            changed(
                                members,
                                member,
                                value -> changed(value, "value", _ -> new JsonInteger(5))))
                    : held)
            .toList();
    var result = new LinkedHashMap<>(checkpoint.members());
    assertTrue(!changed.equals(elements.elements()));
    result.put("elements", new JsonArray(changed));
    return new JsonObject(result);
  }

  private static JsonObject changed(
      JsonValue object, String member, UnaryOperator<JsonValue> change) {
    var members = new LinkedHashMap<>(((JsonObject) object).members());
    members.put(member, change.apply(members.get(member)));
    return new JsonObject(members);
  }

  private static JsonObject object(String member, JsonValue value) {
    return new JsonObject(Map.of(member, value));
  }

  private static void assertError(JsonObject answer, int code) {
    var error = (JsonObject) answer.members().get("error");
    assertTrue(error != null, answer.toString());
    assertEquals(new JsonInteger(code), error.members().get("code"), answer.toString());
  }

  private Path prepare(String name) throws Exception {
    return prepare(name, name);
  }

  private Path prepare(String name, String directory) throws Exception {
    var c = StaleCase.read(StaleCase.ROOT.resolve(name));
    return SolveStaleConformanceTest.prepare(temp, c, temp.resolve(directory));
  }

  /// The options that select the stored snapshot and registry dump of a case's site.
  private static List<String> stored(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot",
        inputs.snapshot().orElseThrow().digits(),
        "--registry",
        inputs.registry().orElseThrow().digits());
  }

  private static JsonNode none() {
    return JSON.getNodeFactory().missingNode();
  }

  /// The result of a successful reply, which the contract's schema accepts.
  private static JsonNode valid(JsonNode reply) throws IOException {
    assertTrue(reply.has("result"), reply::toString);
    JsonNode result = reply.path("result");
    assertTrue(schema().validate(result).isEmpty(), result::toString);
    return result;
  }

  private static com.networknt.schema.Schema schema() throws IOException {
    String name = "serve-pending-solves.schema.json";
    String address = "https://assembly.invalid/schemas/" + name;
    String schema = Files.readString(Path.of("..", "..", "contracts", "schemas", name));
    var config = SchemaRegistryConfig.builder().locale(Locale.ROOT).build();
    var registry =
        SchemaRegistry.withDialect(
            Dialects.getDraft202012(),
            b -> b.schemas(Map.of(address, schema)).schemaRegistryConfig(config));
    var loaded = registry.getSchema(SchemaLocation.of(address));
    loaded.initializeValidators();
    return loaded;
  }

  /// Waits until the file has its text. It is there, still empty, a moment before that, and a test
  /// that lists the site then would find it changed later.
  private static void awaitText(Path file) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (Files.notExists(file) || Files.size(file) == 0) pause(deadline);
  }

  private static void pause(long deadline) throws InterruptedException {
    assertTrue(System.nanoTime() < deadline, "timed out");
    Thread.sleep(POLL_MILLIS);
  }
}
