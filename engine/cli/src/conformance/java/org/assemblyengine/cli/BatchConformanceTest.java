package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Uses an actual CLI process so that both protocol pipes and worker lifetime are observable.
@Timeout(120)
class BatchConformanceTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Path CASES = PendingSolveSite.FIXTURES.resolve("cli-batch/requests.jsonl");
  @TempDir Path temp;

  @Test
  void malformedAndUnsupportedLinesLeaveTheNextCommandIntact() throws Exception {
    try (var batch = new Batch(temp)) {
      var lines = Files.readAllLines(CASES);
      for (var line : lines) batch.send(line);
      batch.send("");
      batch.send("{");
      batch.send("{\"id\":\"\\ud800\"}");
      batch.invalidUtf8();
      batch.send("{\"cancel\":\"late\"}");
      batch.request("next", temp, List.of("check"));
      for (int i = 0; i < 8; i++) assertEquals(error("invalid request"), batch.reply());
      for (String id : List.of("nested", "interactive", "timer")) {
        assertEquals(
            JSON.valueToTree(Map.of("id", id, "error", "unsupported command")), batch.reply());
      }
      assertCommand(batch.reply(), "usage", CaseFiles.run(List.of("--json", "check"), temp));
      for (int i = 0; i < 4; i++) assertEquals(error("invalid request"), batch.reply());
      assertCommand(batch.reply(), "next", CaseFiles.run(List.of("check"), temp));
    }
  }

  private static JsonNode error(String message) {
    return JSON.valueToTree(Map.of("error", message));
  }

  private static void assertCommand(JsonNode reply, String id, CaseFiles.Run fresh) {
    assertEquals(
        JSON.valueToTree(
            Map.of(
                "id", id, "status", fresh.status(), "stdout", fresh.out(), "stderr", fresh.err())),
        reply);
  }

  /// Use the same site paths twice. An offer includes absolute paths and the ledger number.
  @Test
  void freshProcessesAndOneSessionAgreeAcrossSitesAndFailure() throws Exception {
    try (var batch = new Batch(temp)) {
      String previous = "";
      ProcessHandle worker = null;
      for (String name : List.of("one", "two", "batch", "failed", "one", "two")) {
        var site = WorkerReuseConformanceTest.install(temp.resolve("site " + batch.count), name);
        var arguments = solve(site, name.equals("batch"));
        var fresh = fresh(site, arguments);
        var files = CaseFiles.read(site);
        CaseFiles.delete(site);
        WorkerReuseConformanceTest.install(site, name);
        batch.send(
            JSON.writeValueAsString(Map.of("cancel", previous.isEmpty() ? "none" : previous)));
        previous = batch.next(site, arguments);
        assertCommand(batch.reply(), previous, fresh);
        CaseFiles.assertSameFiles(files, CaseFiles.read(site));
        if (name.equals("failed")) {
          assertFalse(Objects.requireNonNull(worker).isAlive());
          worker = null;
        } else {
          var current = batch.process.children().findFirst().orElseThrow();
          if (worker != null) assertEquals(worker, current);
          worker = current;
        }
      }
    }
  }

  @Test
  void anotherCommandReadsTheEditedDesign() throws Exception {
    var site = WorkerReuseConformanceTest.install(temp.resolve("site"), "one");
    var selectors = selectors(site);
    var plan = new ArrayList<>(List.of("--json", "plan"));
    plan.addAll(selectors);
    try (var batch = new Batch(temp)) {
      var first = batch.next(site, plan);
      assertCommand(batch.reply(), first, CaseFiles.run(plan, site));
      Files.writeString(site.resolve("items.ae"), "item b {}\n");
      var stale = solve(site, true);
      var second = batch.next(site, stale);
      var reply = batch.reply();
      assertEquals(second, reply.path("id").asString());
      assertEquals(0, reply.path("status").asInt());
      assertTrue(reply.path("stdout").asString().contains("\"b\""), reply::toString);
      var check = List.of("check", "r-000000000001", "--snapshot", selectors.get(1));
      assertCommand(batch.replyAfter(site, check), "3", CaseFiles.run(check, site));
    }
  }

  private static List<String> selectors(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot", inputs.snapshot().orElseThrow().digits(),
        "--registry", inputs.registry().orElseThrow().digits());
  }

  private static List<String> solve(Path site, boolean stale) throws IOException {
    var arguments = new ArrayList<>(List.of("--json", "solve"));
    arguments.addAll(
        stale
            ? List.of("--stale")
            : List.of("a", "--component", "fixture.reuse", "--solver", "check"));
    arguments.addAll(selectors(site));
    return arguments;
  }

  @Test
  void cancellationAndTimeoutOnlyEndTheNamedSolve() throws Exception {
    try (var batch = new Batch(temp)) {
      for (String mode : List.of("cancelled", "timeout")) {
        var site = WorkerReuseConformanceTest.install(temp.resolve(mode), mode);
        var freshRun =
            new FutureTask<>(() -> WorkerSessionConformanceTest.interruptedSolve(site, mode));
        Thread.ofPlatform().daemon().start(freshRun);
        var expected = freshRun.get(30, TimeUnit.SECONDS);
        var expectedFiles = CaseFiles.read(site);
        CaseFiles.delete(site);
        WorkerReuseConformanceTest.install(site, mode);
        var id = batch.next(site, solve(site, false));
        var worker = batch.waitForJob(site);
        batch.send("{\"cancel\":\"other\"}");
        batch.send(JSON.writeValueAsString(Map.of("cancel", id)));
        var result = batch.reply();
        assertCommand(result, id, expected);
        CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(site));
        assertEquals(
            mode.equals("timeout") ? 3 : 1, result.path("status").asInt(), result::toString);
        assertFalse(worker.isAlive());
        assertFalse(Files.exists(site.resolve(".ae/jobs/serve-1")));
        for (String version : List.of("one", "two")) {
          var next = WorkerReuseConformanceTest.install(temp.resolve(mode + version), version);
          var args = solve(next, false);
          var fresh = fresh(next, args);
          var files = CaseFiles.read(next);
          CaseFiles.delete(next);
          WorkerReuseConformanceTest.install(next, version);
          var nextId = batch.next(next, args);
          assertCommand(batch.reply(), nextId, fresh);
          CaseFiles.assertSameFiles(files, CaseFiles.read(next));
        }
      }
    }
  }

  @Test
  void eitherPipeEndsAnIdleOrRunningWorker() throws Exception {
    for (boolean input : List.of(true, false)) {
      for (boolean idle : List.of(true, false)) {
        var site =
            WorkerReuseConformanceTest.install(
                temp.resolve(input + "-" + idle), idle ? "one" : "cancelled");
        try (var batch = new Batch(temp)) {
          batch.next(site, solve(site, false));
          var worker = batch.waitForJob(site);
          if (idle) assertEquals(0, batch.reply().path("status").asInt());
          if (input) batch.process.getOutputStream().close();
          else batch.process.getInputStream().close();
          batch.ended();
          assertFalse(worker.isAlive());
          if (!idle) assertFalse(Files.exists(site.resolve(".ae/jobs/serve-1")));
        }
      }
    }
  }

  /// A client with a full reply pipe may close its input without ever reading a reply.
  @Test
  void closingInputEndsAWorkerEvenWhenTheReplyCannotBeWritten() throws Exception {
    var site = WorkerReuseConformanceTest.install(temp.resolve("blocked"), "one");
    try (var batch = new Batch(temp)) {
      batch.next(site, solve(site, false));
      var worker = batch.waitForJob(site);
      assertEquals(0, batch.reply().path("status").asInt());
      batch.request("x".repeat(2 * 1024 * 1024), site, List.of("serve"));
      var pipe = batch.process.getInputStream();
      for (int i = 0; i < 1000 && pipe.available() == 0; i++) Thread.sleep(10);
      assertTrue(pipe.available() > 0);
      batch.process.getOutputStream().close();
      batch.ended();
      assertFalse(worker.isAlive());
    }
  }

  /// Capture both streams outside the site. A comparison must also catch changes to the bytes
  /// written by the JVM that owns the command, independently of the solver worker.
  private CaseFiles.Run fresh(Path site, List<String> args) throws IOException {
    var out = Files.createTempFile(temp, "fresh", ".out");
    var err = Files.createTempFile(temp, "fresh", ".err");
    var process =
        launch(site, args).redirectOutput(out.toFile()).redirectError(err.toFile()).start();
    try {
      assertTrue(process.waitFor(30, TimeUnit.SECONDS), "fresh command still running");
      return new CaseFiles.Run(process.exitValue(), Files.readString(out), Files.readString(err));
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException(interrupted);
    } finally {
      process.descendants().forEach(ProcessHandle::destroyForcibly);
      process.destroyForcibly().onExit().join();
    }
  }

  /// Both modes enter through the same CLI with the native access granted by the launcher.
  private static ProcessBuilder launch(Path directory, List<String> args) {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED",
                "-cp",
                System.getProperty("java.class.path"),
                Main.class.getName()));
    command.addAll(args);
    return new ProcessBuilder(command).directory(directory.toFile());
  }

  /// The protocol uses stdout alone. Stderr is kept independently for unexpected process faults.
  private static final class Batch implements AutoCloseable {
    private final Process process;
    private final BufferedReader replies;
    private final Path error;
    private int count;

    Batch(Path directory) throws IOException {
      error = Files.createTempFile(directory, "batch", ".err");
      process = launch(directory, List.of("batch")).redirectError(error.toFile()).start();
      replies =
          new BufferedReader(
              new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    void send(String line) throws IOException {
      process.getOutputStream().write((line + "\n").getBytes(StandardCharsets.UTF_8));
      process.getOutputStream().flush();
    }

    void invalidUtf8() throws IOException {
      process.getOutputStream().write(new byte[] {(byte) 0xff, '\n'});
      process.getOutputStream().flush();
    }

    void request(String id, Path site, List<String> args) throws IOException {
      send(JSON.writeValueAsString(Map.of("id", id, "site", site.toString(), "args", args)));
    }

    String next(Path site, List<String> args) throws IOException {
      var id = Integer.toString(++count);
      request(id, site, args);
      return id;
    }

    JsonNode replyAfter(Path site, List<String> args) throws IOException {
      next(site, args);
      return reply();
    }

    JsonNode reply() throws IOException {
      var line = replies.readLine();
      if (line == null) throw new AssertionError("batch ended: " + Files.readString(error));
      return JSON.readTree(line);
    }

    /// Wait for the component's log, which is written by the job itself.
    ProcessHandle waitForJob(Path site) throws Exception {
      var jobs = site.resolve(".ae/jobs");
      var ledger = jobs.resolve("serve-1");
      for (int i = 0; i < 3000 && process.isAlive(); i++) {
        if (Files.exists(ledger)) {
          var id = Files.readString(ledger).strip();
          var log = jobs.resolve(id).resolve("worker.log");
          if (!id.isEmpty() && Files.exists(log) && Files.size(log) > 0) {
            return process.children().findFirst().orElseThrow();
          }
        }
        Thread.sleep(10);
      }
      throw new AssertionError("no job: " + Files.readString(error));
    }

    void ended() throws IOException {
      try {
        assertTrue(process.waitFor(20, TimeUnit.SECONDS), "batch still running");
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new IOException(interrupted);
      }
      assertEquals(0, process.exitValue(), () -> "batch failed: " + process.exitValue());
      assertEquals("", Files.readString(error));
    }

    @Override
    public void close() throws IOException {
      try {
        process.getOutputStream().close();
        ended();
      } finally {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly().onExit().join();
        replies.close();
      }
    }
  }
}
