package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.workspace.EditorContext;
import org.assemblyengine.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises resynchronization against a real compile waiting to publish.
class ResyncPublicationTest {
  private static final JsonObject OPEN_BARRIER =
      JsonRpc.error(new JsonInteger(2), -32601, "Method not found");
  private static final JsonObject PARSE_ERROR = JsonRpc.error(JsonNull.NULL, -32700, "Parse error");
  private static final int WAIT_SECONDS = 5;
  @TempDir Path site;

  @Test
  void parseErrorPreventsOldDiagnosticsUntilFreshText() throws Exception {
    copySite();
    var timer = new CompileTimer();
    var workerThread = new AtomicReference<Thread>();
    var workers =
        Executors.newSingleThreadExecutor(task -> {
          var thread = new Thread(task, "resync-compile-worker");
          workerThread.set(thread);
          return thread;
        });
    var sessionThreads = Executors.newSingleThreadExecutor();
    var releaseCompile = new CountDownLatch(1);
    var output = new PausedParseError();
    var operations =
        new EditorOperations(
            EditorContext.start(EditorWorkspaceTest.BOTH), new Workspace.Threads(timer, workers));
    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput)) {
      // Keep the real compile behind this task until the server is writing the parse error.
      Future<Boolean> blocker =
          workers.submit(() -> releaseCompile.await(2 * WAIT_SECONDS, TimeUnit.SECONDS));
      var session =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return new LspSession(serverInput, output, operations).run();
                } catch (IOException failure) {
                  throw new UncheckedIOException(failure);
                }
              },
              sessionThreads);
      var client = new LspTransport(InputStream.nullInputStream(), clientOutput);
      openInvalidDocument(client);
      awaitFrame(output.opened, session, "the response after didOpen");
      timer.awaitDispatch();

      clientOutput.write("Content-Length: 1\r\n\r\n{".getBytes(StandardCharsets.US_ASCII));
      clientOutput.flush();
      awaitFrame(output.writingError, session, "the parse error");

      Future<?> drained = workers.submit(() -> {});
      releaseCompile.countDown();
      assertTrue(blocker.get(WAIT_SECONDS, TimeUnit.SECONDS), "compile gate timed out");
      awaitDrainOrPublication(drained, workerThread.get());
      output.releaseError.countDown();
      drained.get(WAIT_SECONDS, TimeUnit.SECONDS);

      client.write(request(4, "ae/elements", Map.of()));
      client.write(request(3, "shutdown", Map.of()));
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(WAIT_SECONDS, TimeUnit.SECONDS));
      assertResyncFrames(output.frames());
    } finally {
      releaseCompile.countDown();
      output.releaseError.countDown();
      try {
        operations.close();
      } finally {
        timer.shutdownNow();
        workers.shutdownNow();
        sessionThreads.shutdownNow();
        assertAll(
            () -> assertTrue(timer.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS), "timer"),
            () -> assertTrue(workers.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS), "worker"),
            () ->
                assertTrue(
                    sessionThreads.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS), "session"));
      }
    }
  }

  private void copySite() throws IOException {
    Path fixture = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-directory", "one-box");
    for (String name :
        List.of(
            "site.ae",
            "floor.ae",
            ".ae/snapshots/bda553f67f242b910b86c6b2b82363ecbf609b26942769601719cf945125a3a7.json",
            ".ae/registry/0fd2c7aea8b8fe911e218e2fc73dfbda98a8421aa3bb9d315ae9e4d4804c40e0.json")) {
      Path target = site.resolve(name);
      Files.createDirectories(target.getParent());
      Files.copy(fixture.resolve(name), target);
    }
  }

  private void openInvalidDocument(LspTransport client) throws IOException {
    client.write(
        request(1, "initialize", Map.of("rootUri", new JsonString(site.toUri().toString()))));
    client.write(JsonRpc.notification("initialized"));
    client.write(
        JsonRpc.notification(
            "textDocument/didOpen",
            new JsonObject(
                Map.of(
                    "textDocument",
                    new JsonObject(
                        Map.of(
                            "uri", new JsonString(site.resolve("floor.ae").toUri().toString()),
                            "version", new JsonInteger(1),
                            "languageId", new JsonString("ae"),
                            "text", new JsonString("cells floor {\n")))))));
    client.write(request(2, "unknown", Map.of()));
  }

  private static JsonObject request(int id, String method, Map<String, JsonValue> params) {
    var members =
        new HashMap<String, JsonValue>(
            Map.of(
                "jsonrpc",
                new JsonString("2.0"),
                "id",
                new JsonInteger(id),
                "method",
                new JsonString(method)));
    if (!params.isEmpty()) {
      members.put("params", new JsonObject(params));
    }
    return new JsonObject(members);
  }

  private static void assertResyncFrames(List<JsonValue> frames) {
    assertEquals(new JsonInteger(1), ((JsonObject) frames.getFirst()).members().get("id"));
    assertEquals(
        List.of(
            OPEN_BARRIER,
            PARSE_ERROR,
            JsonRpc.notification("ae/resync"),
            JsonRpc.error(new JsonInteger(4), -32801, "Content modified"),
            JsonRpc.result(new JsonInteger(3), JsonNull.NULL)),
        frames.subList(1, frames.size()),
        "no diagnostics may follow the parse error before fresh text");
  }

  private static void awaitFrame(
      CompletableFuture<Void> frame, CompletableFuture<Integer> session, String description)
      throws Exception {
    try {
      CompletableFuture.anyOf(frame, session).get(WAIT_SECONDS, TimeUnit.SECONDS);
    } catch (TimeoutException timeout) {
      throw new AssertionError("timed out waiting for " + description, timeout);
    }
    assertTrue(frame.isDone(), () -> "session ended before " + description + ": " + session.join());
  }

  /// The parse-error flush holds the framed writer's monitor. A stale compile that tries to write
  /// cannot drain until that flush returns, so reaching that monitor also completes the race.
  private static void awaitDrainOrPublication(Future<?> drained, Thread worker) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
    while (System.nanoTime() < deadline) {
      try {
        drained.get(10, TimeUnit.MILLISECONDS);
        return;
      } catch (TimeoutException waiting) {
        if (worker.getState() == Thread.State.BLOCKED
            && Arrays.stream(worker.getStackTrace())
                .anyMatch(frame ->
                    frame.getClassName().equals(LspTransport.class.getName())
                        && frame.getMethodName().equals("write"))) {
          return;
        }
      }
    }
    throw new AssertionError(
        "compile neither drained nor reached publication: "
            + Arrays.toString(worker.getStackTrace()));
  }

  /// Observe when the real debounce has handed the latest compile to the worker queue.
  private static final class CompileTimer extends ScheduledThreadPoolExecutor {
    private volatile ScheduledFuture<?> latest;

    CompileTimer() {
      super(1);
    }

    @Override
    public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
      ScheduledFuture<?> scheduled = super.schedule(command, delay, unit);
      latest = scheduled;
      return scheduled;
    }

    void awaitDispatch() throws Exception {
      assertNotNull(latest, "didOpen must schedule a compile");
      latest.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }
  }

  /// Signals after complete frames. The parse error stays in the flush until the test releases it.
  private static final class PausedParseError extends OutputStream {
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final CompletableFuture<Void> opened = new CompletableFuture<>();
    private final CompletableFuture<Void> writingError = new CompletableFuture<>();
    private final CountDownLatch releaseError = new CountDownLatch(1);
    private byte[] body;

    @Override
    public void write(int value) {
      output.write(value);
    }

    @Override
    public void write(byte[] value) {
      output.writeBytes(value);
      // The transport writes the body last, immediately before flushing the frame.
      body = value;
    }

    @Override
    public void flush() throws IOException {
      if (Arrays.equals(body, CanonicalJson.write(OPEN_BARRIER))) {
        opened.complete(null);
      }
      if (Arrays.equals(body, CanonicalJson.write(PARSE_ERROR))) {
        writingError.complete(null);
        try {
          if (!releaseError.await(2 * WAIT_SECONDS, TimeUnit.SECONDS)) {
            throw new IOException("error frame was not released");
          }
        } catch (InterruptedException failure) {
          Thread.currentThread().interrupt();
          throw new IOException(failure);
        }
      }
    }

    List<JsonValue> frames() throws IOException {
      var frames = new ArrayList<JsonValue>();
      var reader =
          new LspTransport(
              new ByteArrayInputStream(output.toByteArray()), OutputStream.nullOutputStream());
      for (var frame = reader.read(); frame.isPresent(); frame = reader.read()) {
        frames.add(assertInstanceOf(ReadResult.Accepted.class, frame.orElseThrow().body()).value());
      }
      return frames;
    }
  }
}
