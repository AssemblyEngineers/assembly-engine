package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
  @TempDir Path site;

  @Test
  void parseErrorPreventsOldDiagnosticsUntilFreshText() throws Exception {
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
    var timer = Executors.newSingleThreadScheduledExecutor();
    var workerThread = new AtomicReference<Thread>();
    var workers =
        Executors.newSingleThreadExecutor(task -> {
          Thread thread = new Thread(task, "resync-compile-worker");
          workerThread.set(thread);
          return thread;
        });
    var sessionThreads = Executors.newSingleThreadExecutor();
    var releaseCompile = new CountDownLatch(1);
    var compileBlocked = new CountDownLatch(1);
    var sawParseError = new CountDownLatch(1);
    var releaseParseError = new CountDownLatch(1);
    var output = new ByteArrayOutputStream();
    var framedOutput =
        new OutputStream() {
          boolean parsing;

          @Override
          public void write(int value) {
            output.write(value);
          }

          @Override
          public void write(byte[] value) throws IOException {
            output.write(value);
            if (new String(value, StandardCharsets.UTF_8).contains("\"code\":-32700"))
              parsing = true;
          }

          @Override
          public void flush() throws IOException {
            if (parsing) {
              parsing = false;
              sawParseError.countDown();
              try {
                if (!releaseParseError.await(10, TimeUnit.SECONDS))
                  throw new IOException("error frame was not released");
              } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IOException(failure);
              }
            }
          }
        };
    var selectors = EditorContext.start(EditorWorkspaceTest.BOTH);
    var operations = new EditorOperations(selectors, new Workspace.Threads(timer, workers));
    try (var serverInput = new PipedInputStream();
        var clientOutput = new PipedOutputStream(serverInput)) {
      var blocker =
          workers.submit(() -> {
            compileBlocked.countDown();
            return releaseCompile.await(10, TimeUnit.SECONDS);
          });
      assertTrue(compileBlocked.await(5, TimeUnit.SECONDS));
      var session =
          sessionThreads.submit(() -> new LspSession(serverInput, framedOutput, operations).run());
      var client = new LspTransport(PipedInputStream.nullInputStream(), clientOutput);
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(1),
                  "method",
                  new JsonString("initialize"),
                  "params",
                  new JsonObject(Map.of("rootUri", new JsonString(site.toUri().toString()))))));
      client.write(JsonRpc.notification("initialized"));
      client.write(
          JsonRpc.notification(
              "textDocument/didOpen",
              new JsonObject(
                  Map.of(
                      "textDocument",
                      new JsonObject(
                          Map.of(
                              "uri",
                              new JsonString(site.resolve("floor.ae").toUri().toString()),
                              "version",
                              new JsonInteger(1),
                              "languageId",
                              new JsonString("ae"),
                              "text",
                              new JsonString("cells floor {\n")))))));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(2),
                  "method",
                  new JsonString("unknown"))));
      // The response proves didOpen was processed before the timer barrier is scheduled.
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (!output.toString(StandardCharsets.UTF_8).contains("\"id\":2")
          && System.nanoTime() < deadline) Thread.sleep(5);
      assertTrue(output.toString(StandardCharsets.UTF_8).contains("\"id\":2"));
      timer.schedule(() -> {}, 1, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
      clientOutput.write("Content-Length: 1\r\n\r\n{".getBytes(StandardCharsets.US_ASCII));
      clientOutput.flush();
      assertTrue(sawParseError.await(5, TimeUnit.SECONDS));
      var drained = workers.submit(() -> {});
      releaseCompile.countDown();
      assertTrue(blocker.get(5, TimeUnit.SECONDS));
      deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      boolean blockedOnPublication = false;
      while (!drained.isDone() && System.nanoTime() < deadline) {
        Thread worker = workerThread.get();
        blockedOnPublication =
            worker.getState() == Thread.State.BLOCKED
                && Arrays.stream(worker.getStackTrace())
                    .anyMatch(frame ->
                        frame.getClassName().equals(LspTransport.class.getName())
                            && frame.getMethodName().equals("write"));
        if (blockedOnPublication) break;
        Thread.sleep(5);
      }
      assertTrue(
          drained.isDone() || blockedOnPublication, "compile must drain or reach publication");
      releaseParseError.countDown();
      drained.get(5, TimeUnit.SECONDS);
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc", new JsonString("2.0"),
                  "id", new JsonInteger(4),
                  "method", new JsonString("ae/elements"))));
      client.write(
          new JsonObject(
              Map.of(
                  "jsonrpc",
                  new JsonString("2.0"),
                  "id",
                  new JsonInteger(3),
                  "method",
                  new JsonString("shutdown"))));
      client.write(JsonRpc.notification("exit"));
      assertEquals(0, session.get(5, TimeUnit.SECONDS));
      var frames = new ArrayList<JsonValue>();
      var reader =
          new LspTransport(
              new ByteArrayInputStream(output.toByteArray()), OutputStream.nullOutputStream());
      for (var frame = reader.read(); frame.isPresent(); frame = reader.read()) {
        frames.add(((ReadResult.Accepted) frame.orElseThrow().body()).value());
      }
      assertEquals(new JsonInteger(1), ((JsonObject) frames.getFirst()).members().get("id"));
      assertEquals(
          List.of(
              JsonRpc.error(new JsonInteger(2), -32601, "Method not found"),
              JsonRpc.error(JsonNull.NULL, -32700, "Parse error"),
              JsonRpc.notification("ae/resync"),
              JsonRpc.error(new JsonInteger(4), -32801, "Content modified"),
              JsonRpc.result(new JsonInteger(3), JsonNull.NULL)),
          frames.subList(1, frames.size()),
          "no diagnostics may follow the parse error before fresh text");
    } finally {
      releaseCompile.countDown();
      releaseParseError.countDown();
      operations.close();
      timer.shutdownNow();
      workers.shutdownNow();
      sessionThreads.shutdownNow();
      assertTrue(timer.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(workers.awaitTermination(5, TimeUnit.SECONDS));
      assertTrue(sessionThreads.awaitTermination(5, TimeUnit.SECONDS));
    }
  }
}
