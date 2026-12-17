package org.assemblyengine.serve;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assemblyengine.serve.Front.notification;
import static org.assemblyengine.serve.Front.request;
import static org.assemblyengine.serve.Front.result;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.serve.FakeChildren.FakeChild;
import org.assemblyengine.workspace.BoundSnapshot;
import org.assemblyengine.workspace.CheckpointCodec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// Replays the authoring load rows through the router, with the compile and worker over pipes.
class WorkerLoadConformanceTest {
  private static final int QUEUE_BYTES = 8_192;
  private static final String COMPONENT = "fixture.tools";
  private static final String JOB = Fingerprint.of("job".getBytes(UTF_8)).digits();
  private static final String JOB_PARAM = "{\"job\":\"" + JOB + "\"}";
  private static final String LIST = "ae/job/list";
  private static final String EMPTY_JOBS = "{\"jobs\":[]}";

  /// Work already open when the new load binds.
  private enum Work {
    IDLE,
    SESSION,
    JOB
  }

  /// The checkpoint at which the row observes the prior worker.
  private enum Point {
    LOAD,
    END
  }

  /// Each row starts with its own prior worker and changes only the named load and work state.
  private record LifetimeRow(boolean changed, Work work, Point point, String expected) {
    static LifetimeRow parse(String line) {
      String[] fields = fields(line, 4);
      boolean changed =
          switch (fields[0]) {
            case "same" -> false;
            case "changed" -> true;
            default -> throw new IllegalArgumentException("unknown load change: " + line);
          };
      var work = Work.valueOf(fields[1].toUpperCase(Locale.ROOT));
      var point = Point.valueOf(fields[2].toUpperCase(Locale.ROOT));
      if (work == Work.IDLE && point == Point.END) {
        throw new IllegalArgumentException("idle work has no end: " + line);
      }
      return new LifetimeRow(changed, work, point, fields[3]);
    }
  }

  /// Proposals share the same running front, so an earlier assignment can satisfy later requests.
  private record AssignmentRow(String load, String worker, String expected) {
    static AssignmentRow parse(String line) {
      String[] fields = fields(line, 3);
      return new AssignmentRow(fields[0], fields[1], fields[2]);
    }
  }

  @ParameterizedTest
  @MethodSource("lifetimeRows")
  void lifetime(LifetimeRow row, @TempDir Path site) throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(QUEUE_BYTES, ledger);
      try {
        var prior = Fingerprint.of("prior load".getBytes(UTF_8));
        var next = row.changed() ? Fingerprint.of("changed load".getBytes(UTF_8)) : prior;
        bind(front, 1, prior);
        var worker = startWork(front, row.work(), prior);
        if (row.work() == Work.JOB) prepareJobObservation(front, worker, row.point());
        var pending = front.ask(worker);
        bind(front, 2, next);
        if (row.point() == Point.END) {
          assertFalse(worker.destroyed(), "the worker retired before its work ended");
          pending = endWork(front, worker, row.work(), pending);
        }
        boolean retired = worker.destroyed();
        assertEquals(row.expected(), retired ? "retired-silently" : "retained");
        if (retired) {
          assertEquals("end", Front.within(pending::get));
          // A successor starts only after the prior worker exits. Any stop notice from that
          // exit would already be queued by the time the successor can take a request.
          checkSuccessor(front, worker, next, row.work() == Work.JOB && row.point() == Point.END);
        } else {
          assertFalse(pending.isDone(), "the retained worker should still be waiting for input");
          assertEquals(List.of(worker), front.children.of(Launcher.Role.WORKER));
        }
        assertEquals(List.of(), front.waiting(), "unexpected client message");
      } finally {
        finish(front);
      }
    }
  }

  @Test
  void cancellingAHeldStartReleasesAnIdleWorkerWithAnOlderLoad() throws Exception {
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var prior = Fingerprint.of("prior load".getBytes(UTF_8));
      var next = Fingerprint.of("changed load".getBytes(UTF_8));
      bind(front, 1, prior);
      var worker = startWork(front, Work.IDLE, prior);
      var idle = front.ask(worker);
      var compiler = front.compile();
      compiler.exit();
      assertTrue(front.read().contains("ae/compile/stopped"));

      front.send(request("2", "ae/job/start", "{}"));
      var replacement = front.children.awaitReplacement(compiler);
      assertEquals("begin initialized", front.take(replacement));
      assertEquals("activate", front.take(replacement));
      bind(front, 2, next);
      assertFalse(worker.destroyed());

      front.send(notification("$/cancelRequest", "{\"id\":2}"));
      assertTrue(front.read().contains("Request cancelled"));
      assertTrue(worker.destroyed(), "the queued start no longer owns the reload barrier");
      assertEquals("end", Front.within(idle::get));
      String hover = request("\"hover\"", "textDocument/hover", "{}");
      front.send(hover);
      assertEquals(hover, front.take(replacement));
      checkSuccessor(front, worker, next, false);
      assertEquals(List.of(), front.waiting());
    } finally {
      finish(front);
    }
  }

  @Test
  void aBackgroundJobCanReleaseTheReloadBarrierWhileItsWorkerWaitsForInput(@TempDir Path site)
      throws Exception {
    try (var ledger = JobLedger.open(site)) {
      var front = Front.initialized(QUEUE_BYTES, ledger);
      try {
        var prior = Fingerprint.of("prior load".getBytes(UTF_8));
        var next = Fingerprint.of("changed load".getBytes(UTF_8));
        bind(front, 1, prior);
        var worker = startWork(front, Work.JOB, prior);
        prepareJobObservation(front, worker, Point.LOAD);
        var idle = front.ask(worker);
        bind(front, 2, next);
        assertFalse(worker.destroyed());

        worker.channel().jobEnded(JOB, stoppedJob());
        worker.awaitOutputHandled();
        checkSuccessor(front, worker, next, true);
        assertEquals("end", Front.within(idle::get));
        assertEquals(List.of(), front.waiting());
      } finally {
        finish(front);
      }
    }
  }

  @Test
  void aCheckpointWithoutKindMetadataCannotReplaceItsRegistration() throws Exception {
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var prior = Fingerprint.of("prior load".getBytes(UTF_8));
      var next = Fingerprint.of("changed load".getBytes(UTF_8));
      bind(front, 1, prior);
      var candidate = checkpoint(2, next);
      var fields = new LinkedHashMap<>(CheckpointCodec.write(candidate).members());
      fields.remove("metadata");
      var compiler = front.compile();
      compiler.report(Controls.prepareBound(2, candidate.id(), new JsonObject(fields)));
      compiler.awaitOutputHandled();
      assertTrue(compiler.destroyed());
      assertTrue(front.read().contains("\"reason\":\"exited\""));

      String hover = request("\"hover\"", "textDocument/hover", "{}");
      front.send(hover);
      var replacement = front.compile();
      var begin = assertInstanceOf(Delivery.Begin.class, front.delivery(replacement));
      var seed = assertInstanceOf(JsonObject.class, begin.seed());
      assertEquals(new JsonInteger(1), seed.members().get("compile"));
      assertEquals(CheckpointCodec.write(checkpoint(1, prior)), seed.members().get("retained"));
      assertEquals("activate", front.take(replacement));
      assertEquals(hover, front.take(replacement));

      var worker = startWork(front, Work.IDLE, prior);
      assertFalse(worker.destroyed());
    } finally {
      finish(front);
    }
  }

  @Test
  void assignment() throws Exception {
    var rows =
        rows("worker-load-assignment", "assignment.txt").stream()
            .map(AssignmentRow::parse)
            .toList();
    var load = rows.getFirst().load();
    var candidates = new HashSet<String>();
    for (var row : rows) {
      assertEquals(load, row.load(), "assignment replay uses one registered load");
      assertTrue(candidates.add(row.worker()), "duplicate worker proposal: " + row);
    }
    var front = Front.initialized(QUEUE_BYTES);
    try {
      var fingerprint = Fingerprint.of(load.getBytes(UTF_8));
      bind(front, 1, fingerprint);
      for (var row : rows) {
        // The router assigns a worker when it has work to route. The candidate name labels
        // the request that offers that opportunity, which the assigned worker must answer.
        String id = json(new JsonString(row.worker()));
        String list = request(id, LIST, "{}");
        int before = front.children.of(Launcher.Role.WORKER).size();
        front.send(list);
        var workers = front.children.of(Launcher.Role.WORKER);
        boolean launched = workers.size() > before;
        assertEquals(row.expected(), launched ? "accepted" : "refused", row.toString());
        assertEquals(1, workers.size(), "one worker for the registered load");
        var worker = workers.getFirst();
        if (launched) assertLoad(front, worker, fingerprint);
        assertEquals(list, front.take(worker));
        reply(front, worker, id, EMPTY_JOBS);
        assertFalse(worker.destroyed(), "the assigned worker must stay live between proposals");
      }
      assertEquals(List.of(), front.waiting(), "unexpected client message");
    } finally {
      finish(front);
    }
  }

  private static Stream<LifetimeRow> lifetimeRows() throws IOException {
    return rows("worker-load-lifetime", "lifetime.txt").stream().map(LifetimeRow::parse);
  }

  private static List<String> rows(String directory, String file) throws IOException {
    Path path = Path.of(System.getProperty("assembly.fixtureRoot"), "authoring", directory, file);
    List<String> lines = Files.readAllLines(path);
    assertFalse(lines.isEmpty(), "no rows in " + file);
    return lines;
  }

  private static String[] fields(String line, int count) {
    String[] fields = line.split(" ", -1);
    assertEquals(count, fields.length, line);
    assertFalse(List.of(fields).contains(""), line);
    return fields;
  }

  private static void bind(Front front, int generation, Fingerprint jar) throws Exception {
    var snapshot = checkpoint(generation, jar);
    var compile = front.compile();
    Front.within(() -> {
      compile.channel().prepareBound(generation, snapshot.id(), CheckpointCodec.write(snapshot));
      return null;
    });
  }

  /// Captures one registration for a test without loading a part.
  private static BoundSnapshot checkpoint(int generation, Fingerprint jar) {
    String digest = jar.digits();
    Map<String, String> fingerprints = Map.of(COMPONENT, jar.text());
    byte[] lock =
        ("{\"components\":{\"" + COMPONENT + "\":\"" + jar.text() + "\"},\"libraries\":{}}")
            .getBytes(UTF_8);
    var load = new EditorResult.RegisteredLoad(fingerprints, List.of(COMPONENT), Optional.of(lock));
    var inputs =
        List.of(
            new EditorResult.Input("jar", ".ae/components/" + digest + ".jar", Optional.of(digest)),
            new EditorResult.Input("lock", "ae.lock", Optional.of(Fingerprint.of(lock).digits())));
    String id = "snapshot-" + generation;
    return new BoundSnapshot(
        id,
        Map.of(),
        Map.of(),
        List.of(),
        Optional.of(generation),
        Optional.of(new EditorResult.Metadata(List.of(), Map.of(), List.of())),
        List.of(),
        Optional.of(inputs),
        new BoundSnapshot.Unknown(),
        Optional.of(load));
  }

  private static FakeChild startWork(Front front, Work work, Fingerprint prior) throws Exception {
    String opening =
        switch (work) {
          case IDLE -> request("1", LIST, "{}");
          case SESSION ->
              request(
                  "1",
                  "ae/tool/begin",
                  "{\"component\":\"" + COMPONENT + "\",\"element\":\"sample\",\"tool\":\"edit\"}");
          case JOB ->
              request(
                  "1",
                  "ae/job/start",
                  "{\"component\":\""
                      + COMPONENT
                      + "\",\"element\":\"sample\",\"solver\":\"solve\"}");
        };
    front.send(opening);
    var worker = front.worker();
    assertLoad(front, worker, prior);
    assertEquals(opening, front.take(worker));
    String body =
        switch (work) {
          case IDLE -> EMPTY_JOBS;
          case SESSION -> {
            worker.channel().toolOpened("1");
            yield "{\"handles\":[],\"overlay\":[],\"picks\":[],\"ranges\":[],\"session\":\"1\"}";
          }
          case JOB -> {
            Front.within(() -> {
              worker.channel().registerJob(new JsonInteger(1), JOB);
              return null;
            });
            yield "{\"directory\":\".ae/jobs/" + JOB + "/\",\"job\":\"" + JOB + "\"}";
          }
        };
    reply(front, worker, "1", body);
    return worker;
  }

  /// Take an ordinary delivery after registration so the next ask can observe a fresh pipe read.
  /// For the end point the reply stays pending, as it does until a running solve finishes.
  private static void prepareJobObservation(Front front, FakeChild worker, Point point)
      throws Exception {
    String probe =
        point == Point.END ? request("2", "ae/job/result", JOB_PARAM) : request("2", LIST, "{}");
    front.send(probe);
    assertEquals(probe, front.take(worker));
    if (point == Point.LOAD) reply(front, worker, "2", EMPTY_JOBS);
  }

  private static CompletableFuture<String> endWork(
      Front front, FakeChild worker, Work work, CompletableFuture<String> pending)
      throws Exception {
    return switch (work) {
      case IDLE -> throw new IllegalArgumentException("idle work has no end");
      case SESSION -> {
        String cancel = request("2", "ae/tool/cancel", "{\"session\":\"1\"}");
        front.send(cancel);
        assertEquals("retained snapshot-2", Front.within(pending::get));
        assertEquals(cancel, front.take(worker));
        worker.channel().toolClosed();
        reply(front, worker, "2", "null");
        yield front.ask(worker);
      }
      case JOB -> {
        var record = stoppedJob();
        worker.channel().jobEnded(JOB, record);
        reply(front, worker, "2", json(record));
        yield pending;
      }
    };
  }

  /// A terminal record the next worker can restore without running the job again.
  private static JsonObject stoppedJob() {
    var empty = new JsonArray(List.of());
    return new JsonObject(
        Map.of(
            "edit", JsonNull.NULL,
            "files", empty,
            "job", new JsonString(JOB),
            "outcome", new JsonString("stopped"),
            "report",
                new JsonObject(Map.of("stops", empty, "summary", new JsonString("Stopped")))));
  }

  private static void checkSuccessor(
      Front front, FakeChild worker, Fingerprint next, boolean completedJob) throws Exception {
    String list = request("3", LIST, "{}");
    front.send(list);
    assertTrue(worker.destroyed(), "the new load must go to the successor");
    var successor = front.children.awaitReplacement(worker);
    assertLoad(front, successor, next);
    if (completedJob) {
      var completed = assertInstanceOf(Delivery.Completed.class, front.delivery(successor));
      assertTrue(completed.jobs().members().containsKey(JOB));
    }
    assertEquals(list, front.take(successor));
    reply(front, successor, "3", EMPTY_JOBS);
  }

  private static void assertLoad(Front front, FakeChild worker, Fingerprint fingerprint)
      throws Exception {
    var retained = assertInstanceOf(Delivery.Retained.class, front.delivery(worker));
    assertEquals(
        Map.of(COMPONENT, fingerprint.text()), retained.load().orElseThrow().fingerprints());
  }

  private static void reply(Front front, FakeChild worker, String id, String body)
      throws Exception {
    String response = result(id, body);
    front.reply(worker, response);
    assertEquals(response, front.read());
  }

  private static String json(JsonValue value) {
    return new String(CanonicalJson.write(value), UTF_8);
  }

  private static void finish(Front front) {
    front.router.finish();
    for (Launcher.Role role : Launcher.Role.values()) {
      front.children.of(role).forEach(FakeChild::exit);
    }
  }
}
