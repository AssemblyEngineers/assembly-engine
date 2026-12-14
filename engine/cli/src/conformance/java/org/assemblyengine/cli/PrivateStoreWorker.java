package org.assemblyengine.cli;

import static org.assemblyengine.cli.PrivateStoreScenario.text;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobLedger;
import org.assemblyengine.serve.JobRecords;

/// Exercises the real serve worker's job frames with the front's ledger owning the job directory.
final class PrivateStoreWorker implements AutoCloseable {
  private static final int PIPE_CAPACITY = 8192;
  private static final int TIMEOUT_SECONDS = 30;
  static final long START = 1;
  static final long PENDING = 2;
  static final long RESULT = 3;
  static final long CANCEL = 4;
  static final long DISCARD = 5;
  private final PipedOutputStream front;
  private final ExecutorService executor;
  private final ChildChannel channel;
  private final WorkerJobs jobs;
  private final Delivery.Retained retained;
  private final ByteArrayOutputStream output;
  private final String job;
  private final java.nio.file.Path root;

  /// Prepares the retained generation and provides the acknowledgement required before job I/O.
  PrivateStoreWorker(PrivateStoreSite site, JobLedger ledger) throws Exception {
    root = site.root();
    retained = site.retained(ledger.number());
    job = id(retained, ledger.number());
    ledger.register(job);
    var input = new PipedInputStream(PIPE_CAPACITY);
    front = new PipedOutputStream(input);
    front.write(JobsCapturedConformanceTest.ack(job));
    front.flush();

    output = new ByteArrayOutputStream();
    channel = new ChildChannel(input, output);
    executor = Executors.newSingleThreadExecutor();
    jobs =
        new WorkerJobs(
            site.root(), new WorkerTools(site.root(), new WorkerLists(site.root())), executor);
  }

  /// Computes the id from the front's retained generation and ledger slot.
  private static String id(Delivery.Retained retained, long session) {
    return Fingerprint.of(
            new JsonObject(
                Map.of(
                    "component", new JsonString(PrivateStoreSite.COMPONENT),
                    "solver", new JsonString("route"),
                    "element", new JsonString("rail"),
                    "snapshot", new JsonString(retained.snapshot().orElseThrow()),
                    "serve", new JsonInteger(session))))
        .digits();
  }

  /// Queues the solve on the worker's serialized authoring executor.
  void start() throws IOException {
    var start =
        PrivateStoreSite.json(
            """
            {"id":1,"method":"ae/job/start","params":{
              "component":"fixture.infrastructure","solver":"route",
              "target":{"path":"track.ae","start":{"line":0,"character":0}}
            }}
            """);
    jobs.handle(channel, start, retained);
  }

  /// Issues a real result, cancel or discard request for the registered job.
  void request(long id, String method) throws IOException {
    request(id, method, retained);
  }

  /// Supplies the current open buffer without changing the job's captured generation.
  void resultWithBuffer(long id, String source, long version) throws IOException {
    var load = retained.load().orElseThrow();
    var buffer =
        new JsonObject(
            Map.of(
                "path", new JsonString("track.ae"),
                "text", new JsonString(source),
                "version", new JsonInteger(version)));
    var current = new Delivery.Current(load.current().initialization(), List.of(buffer));

    var updated =
        new Delivery.Load(
            load.fingerprints(),
            load.uses(),
            load.kinds(),
            load.checkpoint(),
            load.sessions(),
            current,
            load.serve());
    var delivery =
        new Delivery.Retained(retained.snapshot(), retained.blocked(), Optional.of(updated));
    request(id, "result", delivery);
  }

  private void request(long id, String method, Delivery.Retained delivery) throws IOException {
    var request =
        new JsonObject(
            Map.of(
                "id",
                new JsonInteger(id),
                "method",
                new JsonString("ae/job/" + method),
                "params",
                new JsonObject(Map.of("job", new JsonString(job)))));
    jobs.handle(channel, request, delivery);
  }

  /// Establishes that staging and publication have both completed before reading results.
  void awaitEnd() throws Exception {
    awaitIdle();
    assertEquals(job, text(response(START), "job"));
    assertEquals(List.of(job), JobRecords.registered(output.toByteArray()));
  }

  void awaitIdle() throws Exception {
    executor.submit(() -> {}).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  String job() {
    return job;
  }

  JsonObject completedJobs() throws IOException {
    return JobRecords.read(output.toByteArray());
  }

  JsonObject response(long request) throws IOException {
    var result = JobRecords.response(output.toByteArray(), request);
    if (result.members().get("edit") instanceof JsonObject) OfferDecoder.decode(root, result);
    return result;
  }

  JsonObject startError() throws IOException {
    return (JsonObject) JobRecords.message(output.toByteArray(), START).members().get("error");
  }

  void assertAcknowledged(long request) throws IOException {
    assertEquals(
        JsonNull.NULL, JobRecords.message(output.toByteArray(), request).members().get("result"));
  }

  @Override
  public void close() throws IOException {
    try (front;
        executor) {
      executor.shutdownNow();
      channel.close();
    }
  }
}
