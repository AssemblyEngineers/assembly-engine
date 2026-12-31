package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.jdi.Bootstrap;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.EventRequest;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.store.LockHolder;
import org.jspecify.annotations.Nullable;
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
      for (var line : lines) {
        batch.send(line.replace("\"plan\",", "\"plan\",\"--assembly\",\"bay\","));
      }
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
    var plan = plan(site);
    try (var batch = new Batch(temp)) {
      var first = batch.next(site, plan);
      assertCommand(batch.reply(), first, CaseFiles.run(plan, site));
      Files.writeString(site.resolve("bay/items.ae"), "item b {}\n");
      var stale = solve(site, true);
      var second = batch.next(site, stale);
      var reply = batch.reply();
      assertEquals(second, reply.path("id").asString());
      assertEquals(0, reply.path("status").asInt());
      assertTrue(reply.path("stdout").asString().contains("\"bay.b\""), reply::toString);
      var check = List.of("check", "r-000000000001", "--snapshot", selectors.get(1));
      assertCommand(batch.replyAfter(site, check), "3", CaseFiles.run(check, site));
    }
  }

  /// A plan waiting on the snapshot store cannot keep the worker alive after either pipe closes.
  @Test
  void eitherPipeEndsAPlanWaitingForTheSnapshotLock() throws Exception {
    for (boolean input : List.of(true, false)) {
      var site = WorkerReuseConformanceTest.install(temp.resolve("blocked-" + input), "one");
      var lock = site.resolve(".ae-world/snapshots/.plan.lock");
      var waiting = temp.resolve("waiting-" + input);
      try (var batch = new Batch(temp, waiting)) {
        batch.next(site, solve(site, false));
        var worker = batch.waitForJob(site);
        assertEquals(0, batch.reply().path("status").asInt());
        if (Files.notExists(lock)) Files.createFile(lock);
        try (var _ = LockHolder.exclusive(lock)) {
          batch.next(site, plan(site));
          batch.awaitLock(waiting);
          if (input) batch.process.getOutputStream().close();
          else batch.process.getInputStream().close();
          batch.ended();
          assertFalse(worker.isAlive());
        }
      }
    }
  }

  /// The publication lock follows compilation. Moving the alias here must not move the writes.
  @Test
  void publicationStaysAtTheCapturedSiteAndTheNextRequestFollowsTheAlias() throws Exception {
    var first = WorkerReuseConformanceTest.install(temp.resolve("a"), "empty");
    var second = WorkerReuseConformanceTest.install(temp.resolve("b"), "empty");
    var alias = Files.createSymbolicLink(temp.resolve("site"), first);
    var lock = Files.createFile(first.resolve(".ae-world/.publish.lock"));
    var waiting = temp.resolve("publication");
    var args = plan(first);
    try (var batch = new Batch(temp, waiting)) {
      try (var _ = LockHolder.exclusive(lock)) {
        var id = batch.next(alias, args);
        batch.awaitLock(waiting);
        batch.send(JSON.writeValueAsString(Map.of("cancel", id)));
        Files.delete(alias);
        Files.createSymbolicLink(alias, second);
      }
      assertEquals(0, batch.reply().path("status").asInt());
      assertTrue(Files.isDirectory(first.resolve(".ae-world/plans")));
      assertTrue(Files.isRegularFile(first.resolve(".ae-world/protections.json")));
      assertFalse(Files.exists(second.resolve(".ae-world/plans")));
      assertFalse(Files.exists(second.resolve(".ae-world/protections.json")));
      assertEquals(0, batch.replyAfter(alias, args).path("status").asInt());
      assertTrue(Files.isDirectory(second.resolve(".ae-world/plans")));
      assertTrue(Files.isRegularFile(second.resolve(".ae-world/protections.json")));
    }
  }

  @Test
  void missingSitesRetainTheOrdinaryCommandDiagnostics() throws Exception {
    var site = WorkerReuseConformanceTest.install(temp.resolve("site"), "empty");
    var missing = temp.resolve("missing");
    try (var batch = new Batch(temp)) {
      for (var args :
          List.of(plan(site), List.of("check", "r-000000000001", "--snapshot", "abcd"))) {
        var id = batch.next(missing, args);
        assertCommand(batch.reply(), id, CaseFiles.run(args, missing));
      }
    }
  }

  private static List<String> plan(Path site) throws IOException {
    var args = new ArrayList<>(List.of("--json", "plan", "--assembly", "bay"));
    args.addAll(selectors(site));
    return args;
  }

  private static List<String> selectors(Path site) throws IOException {
    var inputs = StaleRun.inputs(site);
    return List.of(
        "--snapshot", inputs.snapshot().orElseThrow().digits(),
        "--registry", inputs.registry().orElseThrow().digits());
  }

  private static List<String> solve(Path site, boolean stale) throws IOException {
    var arguments = new ArrayList<>(List.of("--json", "solve", "--assembly", "bay"));
    arguments.addAll(
        stale
            ? List.of("--stale")
            : List.of("a", "--component", "fixture.reuse", "--solver", "check"));
    arguments.addAll(selectors(site));
    return arguments;
  }

  @Test
  void cancellationAndTimeoutOnlyEndTheNamedSolve() throws Exception {
    try (var batch = Batch.observingProgress(temp)) {
      for (String mode : List.of("cancelled", "timeout")) {
        var site = WorkerReuseConformanceTest.install(temp.resolve(mode), mode);
        var freshRun =
            new FutureTask<>(() -> WorkerSessionConformanceTest.interruptedSolve(site, mode));
        Thread.ofPlatform().daemon().start(freshRun);
        var expected = freshRun.get(30, TimeUnit.SECONDS);
        var expectedFiles = CaseFiles.read(site);
        CaseFiles.delete(site);
        WorkerReuseConformanceTest.install(site, mode);
        batch.armProgress();
        var id = batch.next(site, solve(site, false));
        batch.awaitProgress();
        var worker = batch.process.children().findFirst().orElseThrow();
        batch.send("{\"cancel\":\"other\"}");
        batch.send(JSON.writeValueAsString(Map.of("cancel", id)));
        var result = batch.reply();
        assertCommand(result, id, expected);
        CaseFiles.assertSameFiles(expectedFiles, CaseFiles.read(site));
        assertEquals(
            mode.equals("timeout") ? 3 : 1, result.path("status").asInt(), result::toString);
        assertFalse(worker.isAlive());
        assertFalse(Files.exists(site.resolve(".ae-world/jobs/serve-1")));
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
          if (!idle) assertFalse(Files.exists(site.resolve(".ae-world/jobs/serve-1")));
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
    return launch(directory, Main.class, args);
  }

  private static ProcessBuilder launch(Path directory, Class<?> entry, List<String> args) {
    var command =
        new ArrayList<>(
            List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--enable-native-access=ALL-UNNAMED",
                "-cp",
                System.getProperty("java.class.path"),
                entry.getName()));
    command.addAll(args);
    return new ProcessBuilder(command).directory(directory.toFile());
  }

  /// Observe a real blocking lock call in the CLI process without adding a production hook.
  public static final class LockProbe {
    public static void main(String[] args) {
      Thread.ofPlatform().daemon().start(() -> observe(Path.of(args[0])));
      Main.main(new String[] {"batch"});
    }

    private static void observe(Path waiting) {
      try {
        while (true) {
          for (var stack : Thread.getAllStackTraces().values()) {
            if (Arrays.stream(stack)
                    .anyMatch(frame -> frame.getClassName().equals(PlanCommand.class.getName()))
                && Arrays.stream(stack)
                    .anyMatch(frame ->
                        frame.getMethodName().equals("lock")
                            && frame.getClassName().endsWith(".FileChannelImpl"))) {
              Files.createFile(waiting);
              return;
            }
          }
          Thread.sleep(10);
        }
      } catch (IOException | InterruptedException failure) {
        throw new IllegalStateException(failure);
      }
    }
  }

  /// The protocol uses stdout alone. Stderr is kept independently for unexpected process faults.
  private static final class Batch implements AutoCloseable {
    private final Process process;
    private final BufferedReader replies;
    private final Path error;
    private @Nullable VirtualMachine observed;
    private int count;

    Batch(Path directory) throws IOException {
      this(directory, launch(directory, List.of("batch")));
    }

    Batch(Path directory, Path waiting) throws IOException {
      this(directory, launch(directory, LockProbe.class, List.of(waiting.toString())));
    }

    private Batch(Path directory, ProcessBuilder command) throws IOException {
      error = Files.createTempFile(directory, "batch", ".err");
      process = command.redirectError(error.toFile()).start();
      replies =
          new BufferedReader(
              new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    }

    /// The batch reply holds the command's output until it ends. Observe the CLI over loopback so
    /// the test can cancel once the command has begun rendering its progress event.
    static Batch observingProgress(Path directory) throws Exception {
      var listener =
          Bootstrap.virtualMachineManager().listeningConnectors().stream()
              .filter(connector -> connector.name().equals("com.sun.jdi.SocketListen"))
              .findFirst()
              .orElseThrow();
      var args = listener.defaultArguments();
      args.get("localAddress").setValue("127.0.0.1");
      args.get("timeout").setValue("30000");
      var address = listener.startListening(args);
      try {
        var command = launch(directory, List.of("batch"));
        command
            .command()
            .add(1, "-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,address=" + address);
        var batch = new Batch(directory, command);
        try {
          var vm = listener.accept(args);
          batch.observed = vm;
          var prepare = vm.eventRequestManager().createClassPrepareRequest();
          prepare.addClassFilter(EventJson.class.getName());
          prepare.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
          prepare.enable();
          nextEvent(vm).resume();
          return batch;
        } catch (Exception | AssertionError failure) {
          batch.process.destroyForcibly().onExit().join();
          throw failure;
        }
      } finally {
        listener.stopListening(args);
      }
    }

    private static EventSet nextEvent(VirtualMachine vm) throws InterruptedException {
      var events = vm.eventQueue().remove(30000);
      if (events == null) throw new AssertionError("no batch event");
      return events;
    }

    void armProgress() {
      var requests = Objects.requireNonNull(observed).eventRequestManager();
      for (var progress : requests.breakpointRequests()) progress.enable();
    }

    /// A worker can flush progress while the command is still waiting to dequeue it. A breakpoint
    /// in the encoder signals that the command has taken the message and will finish writing it
    /// before its next interruptible wait. Ignore progress from the intervening successful solves.
    void awaitProgress() throws InterruptedException {
      var vm = Objects.requireNonNull(observed);
      var events = nextEvent(vm);
      if (events.iterator().next() instanceof ClassPrepareEvent prepared) {
        try {
          var method = prepared.referenceType().methodsByName("solveProgress").getFirst();
          var progress = vm.eventRequestManager().createBreakpointRequest(method.location());
          progress.setSuspendPolicy(EventRequest.SUSPEND_NONE);
          progress.enable();
        } finally {
          events.resume();
        }
        events = nextEvent(vm);
      }
      if (!(events.iterator().next() instanceof BreakpointEvent progress))
        throw new AssertionError("no solve progress");
      progress.request().disable();
    }

    /// Wait for the observed lock call, not a fixed delay after sending the command.
    void awaitLock(Path waiting) throws InterruptedException {
      for (int i = 0; i < 3000 && process.isAlive(); i++) {
        if (Files.exists(waiting)) return;
        Thread.sleep(10);
      }
      throw new AssertionError("command did not reach the lock");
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
      var jobs = site.resolve(".ae-world/jobs");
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
        var vm = observed;
        if (vm != null && process.isAlive()) vm.dispose();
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
