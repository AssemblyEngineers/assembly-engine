package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Delivery;
import org.assemblyengine.serve.JobFront;
import org.assemblyengine.serve.Worker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Tests retained job results through the Router, a process replacement and the real handler.
class WorkerJobReplacementTest {
  private static final int TIMEOUT_SECONDS = 10;
  private static final String START_PARAMS =
      """
      {"component":"fixture.transport","solver":"route",
       "target":{"path":"track.ae","start":{"line":0,"character":0}}}
      """;

  @TempDir Path site;

  @Test
  void cancelTimeoutRetainsAStoppedResultAfterExitAndCleanup() throws Exception {
    String job = "a".repeat(64);
    Path directory = directory(job);
    try (var authoring = new JobTestExecutor();
        var front = new JobFront(site)) {
      front.send(1, "start", START_PARAMS);
      var worker = front.worker();
      assertInstanceOf(Delivery.Retained.class, worker.take());
      assertInstanceOf(Delivery.Message.class, worker.take());
      worker.channel().registerJob(new JsonInteger(1), job);
      Files.createDirectory(directory);
      Files.writeString(directory.resolve("partial"), "unfinished");
      worker
          .channel()
          .send(
              new JsonObject(
                  Map.of(
                      "id",
                      new JsonInteger(1),
                      "jsonrpc",
                      new JsonString("2.0"),
                      "result",
                      new JsonObject(Map.of("job", new JsonString(job))))));
      front.response(1);

      front.send(2, "cancel", jobParams(job));
      assertInstanceOf(Delivery.Message.class, worker.take());
      worker.holdExit();
      try {
        front.fireCancelTimeout();
        assertWorkerStopped(front.response(2), "cancel_timeout");
        front.send(3, "result", jobParams(job));
        assertEquals(1, front.workersStarted());
        assertTrue(Files.exists(directory));
      } finally {
        worker.exit();
        worker.releaseExit();
      }
      assertStopNotice(front.read(), "cancel_timeout", new JsonArray(List.of(new JsonString(job))));
      assertFalse(Files.exists(directory));

      var stopped = object(replacementResponse(front, authoring, 3), "result");
      assertEquals(Set.of("job", "outcome", "files", "report", "edit"), stopped.members().keySet());
      assertEquals(new JsonString(job), stopped.members().get("job"));
      assertEquals(new JsonString("stopped"), stopped.members().get("outcome"));
      assertEquals(JsonNull.NULL, stopped.members().get("edit"));
      assertEquals(new JsonArray(List.of()), stopped.members().get("files"));
      var report = object(stopped, "report");
      assertEquals(Set.of("summary", "stops"), report.members().keySet());
      assertInstanceOf(JsonString.class, report.members().get("summary"));
      assertEquals(new JsonArray(List.of()), report.members().get("stops"));
    }
  }

  @Test
  void discardInterruptedAfterUnlinkCannotRestoreTheSolution() throws Exception {
    var transport = TransportJobSite.install(site, WorkerListFixtures.Variant.SOLVE);
    transport.writeTrackSite("transport track {}\n");
    var checkpoint = WorkerListFixtures.checkpoint(site);
    System.setProperty("assembly.solveFixtureResult", "route.bin");
    try (var authoring = new JobTestExecutor();
        var front = new JobFront(site)) {
      front.bind(1, TransportJobSite.snapshot(checkpoint), checkpoint);
      front.send(1, "start", START_PARAMS);
      var worker = front.worker();
      var discarded = new DiscardReportGate();
      var original = runWorker(worker.channel(discarded::wrap), authoring);
      try {
        String job =
            ((JsonString) object(front.response(1), "result").members().get("job")).value();
        front.send(2, "result", jobParams(job));
        var result = object(front.response(2), "result");
        assertEquals(new JsonString("done"), result.members().get("outcome"));
        assertInstanceOf(JsonObject.class, result.members().get("edit"));
        assertTrue(Files.exists(directory(job).resolve("solution")));

        front.send(3, "discard", jobParams(job));
        assertTrue(discarded.reached.await(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        assertFalse(Files.exists(directory(job)));
        worker.exit();
        assertWorkerStopped(front.response(3), "exited");
        assertStopNotice(front.read(), "exited", new JsonArray(List.of()));
        front.send(4, "result", jobParams(job));
        var unknown = object(replacementResponse(front, authoring, 4), "error");
        assertEquals(new JsonInteger(-32602), unknown.members().get("code"));
        assertEquals(new JsonString("Unknown job"), unknown.members().get("message"));
        assertEquals(new JsonString(job), object(unknown, "data").members().get("job"));
      } finally {
        discarded.release.countDown();
        worker.exit();
        original.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
      }
    } finally {
      System.clearProperty("assembly.solveFixtureResult");
    }
  }

  private JsonObject replacementResponse(JobFront front, JobTestExecutor authoring, long id)
      throws Exception {
    assertEquals(2, front.workersStarted());
    var channel = front.worker().channel();
    var running = runWorker(channel, authoring);
    try {
      return front.response(id);
    } finally {
      channel.close();
      running.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
  }

  private CompletableFuture<IOException> runWorker(
      ChildChannel channel, JobTestExecutor authoring) {
    var lists = new WorkerLists(site);
    var jobs = new WorkerJobs(site, new WorkerTools(site, lists), authoring);
    var ended = new CompletableFuture<IOException>();
    Thread.ofVirtual()
        .start(() -> {
          try {
            Worker.run(channel, lists, (_, _, _) -> {}, jobs, authoring);
            ended.complete(null);
          } catch (IOException failure) {
            ended.complete(failure);
          } catch (RuntimeException | Error failure) {
            ended.completeExceptionally(failure);
          }
        });
    return ended;
  }

  private Path directory(String job) {
    return site.resolve(".ae/jobs").resolve(job);
  }

  private static String jobParams(String job) {
    return "{\"job\":\"" + job + "\"}";
  }

  private static JsonObject object(JsonObject value, String member) {
    return assertInstanceOf(JsonObject.class, value.members().get(member), value.toString());
  }

  private static void assertWorkerStopped(JsonObject response, String reason) {
    var error = object(response, "error");
    assertEquals(new JsonString("Worker stopped"), error.members().get("message"));
    assertEquals(new JsonString(reason), object(error, "data").members().get("reason"));
  }

  private static void assertStopNotice(JsonObject response, String reason, JsonArray jobs) {
    assertEquals(new JsonString("ae/worker/stopped"), response.members().get("method"));
    var params = object(response, "params");
    assertEquals(new JsonString(reason), params.members().get("reason"));
    assertEquals(jobs, params.members().get("jobs"));
  }

  /// Holds the kind fragment so the front cannot commit this report before process exit.
  private static final class DiscardReportGate {
    private final CountDownLatch reached = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private OutputStream wrap(OutputStream output) {
      return new FilterOutputStream(output) {
        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
          var text = new String(bytes, offset, length, StandardCharsets.UTF_8);
          if (text.contains("\"data\":\"job_discarded\"")) awaitExit();
          out.write(bytes, offset, length);
        }
      };
    }

    private void awaitExit() throws IOException {
      reached.countDown();
      try {
        if (!release.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
          throw new IOException("discard report was not released");
        }
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException(failure);
      }
    }
  }
}
