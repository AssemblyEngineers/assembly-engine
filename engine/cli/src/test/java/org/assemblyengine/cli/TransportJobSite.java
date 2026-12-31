package org.assemblyengine.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobRecords;
import org.assemblyengine.serve.WorkerTestWire;

/// Builds the disk and protocol inputs for jobs using the transport component.
record TransportJobSite(Path root, Map<String, String> components) {
  static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "jobs");
  private static final String COMPONENT = "fixture.transport";
  private static final long NO_TOOL_SESSIONS = 0;
  private static final long FIRST_SERVE = 1;

  /// Install the same solver in a world for sessions that open through the public CLI.
  static TransportJobSite installWorld(Path root, WorkerListFixtures.Variant variant, String design)
      throws IOException {
    var mapping = new TreeMap<>(WorkerListFixtures.installWorld(root, variant));
    mapping.remove("fixture.roads");
    writeLockFile(root.resolve("world.lock"), mapping);
    WorkerListFixtures.world(root, "min = [0, 0, 0] max = [9, 9, 9]", "\"fixture.transport\"");
    Files.writeString(root.resolve("bay/track.ae"), design);
    return new TransportJobSite(root, Map.copyOf(mapping));
  }

  static TransportJobSite install(Path root, WorkerListFixtures.Variant variant)
      throws IOException {
    var mapping = new TreeMap<>(WorkerListFixtures.install(root, variant));
    mapping.remove("fixture.roads");
    writeLock(root, mapping);
    return new TransportJobSite(root, Map.copyOf(mapping));
  }

  static void writeLock(Path root, Map<String, String> mapping) throws IOException {
    writeLockFile(root.resolve("ae.lock"), mapping);
  }

  private static void writeLockFile(Path lock, Map<String, String> mapping) throws IOException {
    var components = new TreeMap<String, JsonValue>();
    mapping.forEach((name, digest) -> components.put(name, new JsonString(digest)));
    Files.write(
        lock,
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));
  }

  void writeTrackSite(String track) throws IOException {
    if (Files.isRegularFile(root.resolve("world.ae"))) {
      Files.writeString(root.resolve("bay/track.ae"), track);
      return;
    }
    Files.writeString(
        root.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(root.resolve("track.ae"), track);
  }

  static String snapshot(JsonObject checkpoint) {
    return ((JsonString) checkpoint.members().get("id")).value();
  }

  static JsonObject transfer(JsonObject checkpoint) {
    return (JsonObject)
        ((ReadResult.Accepted) CanonicalJson.readValue(CanonicalJson.write(checkpoint))).value();
  }

  Delivery.Retained retained(JsonObject checkpoint) {
    return retained(snapshot(checkpoint), checkpoint);
  }

  /// A recovery case can advertise the original id even when the transferred capture is invalid.
  Delivery.Retained retained(String snapshot, JsonObject checkpoint) {
    var load =
        new Delivery.Load(
            components,
            List.of(COMPONENT),
            List.of(),
            Optional.of(checkpoint),
            NO_TOOL_SESSIONS,
            current(root),
            FIRST_SERVE);
    return new Delivery.Retained(Optional.of(snapshot), false, Optional.of(load));
  }

  static Delivery.Current current(Path root) {
    return new Delivery.Current(
        new JsonObject(
            Map.of(
                "rootUri",
                new JsonString(root.toUri().toString()),
                "capabilities",
                new JsonObject(Map.of()))),
        List.of());
  }

  static JsonObject inspectTool(long id) {
    return targetRequest(id, "ae/tool/begin", "tool", "inspect");
  }

  private static JsonObject targetRequest(long id, String method, String role, String name) {
    return targetRequest(id, method, role, name, "track.ae");
  }

  private static JsonObject targetRequest(
      long id, String method, String role, String name, String path) {
    var start = new JsonObject(Map.of("line", new JsonInteger(0), "character", new JsonInteger(0)));
    var target = new JsonObject(Map.of("path", new JsonString(path), "start", start));
    return request(
        id,
        method,
        Map.of(
            "component", new JsonString(COMPONENT), role, new JsonString(name), "target", target));
  }

  private static JsonObject request(long id, String method, Map<String, JsonValue> params) {
    return new JsonObject(
        Map.of(
            "id",
            new JsonInteger(id),
            "method",
            new JsonString(method),
            "params",
            new JsonObject(params)));
  }

  Job worker(Delivery.Retained retained, String solver, String element) throws Exception {
    return new Job(root, retained, solver, element);
  }

  /// Speaks the front's registration handshake and then observes the worker's real frames.
  static final class Job implements AutoCloseable {
    private static final int PIPE_CAPACITY = 8192;
    private final Delivery.Retained retained;
    private final String solver;
    private final String id;
    private final ByteArrayOutputStream output;
    private final ChildChannel channel;
    private final PipedOutputStream front;
    private final JobTestExecutor executor = new JobTestExecutor();
    private final WorkerJobs worker;
    private final String path;

    private Job(Path root, Delivery.Retained retained, String solver, String element)
        throws Exception {
      this.retained = retained;
      this.solver = solver;
      id =
          Fingerprint.of(
                  new JsonObject(
                      Map.of(
                          "component", new JsonString(COMPONENT),
                          "solver", new JsonString(solver),
                          "element", new JsonString(element),
                          "snapshot", new JsonString(retained.snapshot().orElseThrow()),
                          "serve", new JsonInteger(FIRST_SERVE))))
              .digits();
      byte[] acknowledgement = JobsCapturedConformanceTest.ack(id);
      var input = new PipedInputStream(PIPE_CAPACITY);
      front = new PipedOutputStream(input);
      front.write(acknowledgement);
      front.flush();
      output = WorkerTestWire.acknowledgeDiscards(front);
      channel = new ChildChannel(input, output);
      boolean world = Files.isRegularFile(root.resolve("world.ae"));
      path = world ? "bay/track.ae" : "track.ae";
      var paths =
          world
              ? JobPaths.world(org.assemblyengine.engine.WorldLayout.open(root))
              : JobPaths.original(root);
      worker =
          new WorkerJobs(
              paths,
              new WorkerTools(root, new WorkerLists(paths.engine())),
              executor,
              new WorkerLog(java.io.OutputStream.nullOutputStream()));
    }

    String id() {
      return id;
    }

    void start(long requestId) throws IOException {
      var start = targetRequest(requestId, "ae/job/start", "solver", solver, path);
      worker.handle(channel, start, retained);
    }

    void awaitIdle() throws Exception {
      executor.awaitIdle();
    }

    void request(long requestId, String method) throws IOException {
      worker.handle(
          channel,
          TransportJobSite.request(
              requestId, "ae/job/" + method, Map.of("job", new JsonString(id))),
          retained);
    }

    List<String> registered() throws IOException {
      return JobRecords.registered(output.toByteArray());
    }

    JsonObject message(long requestId) throws IOException {
      return JobRecords.message(output.toByteArray(), requestId);
    }

    JsonObject response(long requestId) throws IOException {
      return JobRecords.response(output.toByteArray(), requestId);
    }

    @Override
    public void close() throws IOException {
      try (front;
          executor) {
        channel.close();
      }
    }
  }
}
