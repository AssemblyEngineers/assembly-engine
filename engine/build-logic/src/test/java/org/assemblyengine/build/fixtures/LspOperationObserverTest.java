package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Checks that observer startup and unexpected target loss cannot pass silently.
class LspOperationObserverTest {
  private static final Duration TIMEOUT = Duration.ofSeconds(5);
  @TempDir Path temporary;

  @Test
  void recognizesExitDuringTheProcessObservation() throws Exception {
    Path stat = temporary.resolve("stat");
    long pid = 123;
    long started = 456;
    int threads = 1;
    long flags = 0;
    var original = new LspOperationObserver.LinuxProcess(pid, started, 'S', threads, flags);

    var reads = new AtomicInteger();
    ProcessHandle exiting =
        (ProcessHandle)
            Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(),
                new Class<?>[] {ProcessHandle.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "pid" -> pid;
                      case "isAlive" -> reads.getAndIncrement() == 0;
                      default ->
                          throw new AssertionError("unexpected process observation: " + method);
                    });

    var vanished = LspOperationObserver.ProcessExitObservation.observe(exiting, original, stat);
    assertTrue(vanished.aliveBefore());
    assertTrue(vanished.current().isEmpty());
    assertTrue(!vanished.aliveAfter());
    assertTrue(vanished.isTerminated());
    int expectedLivenessReads = 2;
    assertEquals(expectedLivenessReads, reads.get());

    ProcessHandle live =
        (ProcessHandle)
            Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(),
                new Class<?>[] {ProcessHandle.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "pid" -> pid;
                      case "isAlive" -> true;
                      default ->
                          throw new AssertionError("unexpected process observation: " + method);
                    });
    assertTrue(
        !LspOperationObserver.ProcessExitObservation.observe(live, original, stat).isTerminated());
    for (String content :
        List.of(
            "malformed",
            "123 (java) Z " + "0 ".repeat(16) + "2 0 456 0\n",
            "123 (java) Z " + "0 ".repeat(16) + "1 0 457 0\n",
            "124 (java) Z " + "0 ".repeat(16) + "1 0 456 0\n")) {
      Files.writeString(stat, content);
      assertTrue(
          !LspOperationObserver.ProcessExitObservation.observe(live, original, stat)
              .isTerminated());
    }
  }

  @Test
  void recognizesTheFinalExactLeaderAfterAGroupObservationFails() throws Exception {
    long pid = 123;
    long started = 456;
    long otherPid = 124;
    long reusedStart = 457;
    long flags = 4;

    int initialThreads = 2;
    int finalThreads = 1;
    var original = new LspOperationObserver.LinuxProcess(pid, started, 'S', initialThreads, flags);

    Path stat = temporary.resolve("stat");
    String initial = linuxStat(pid, started, 'Z', initialThreads, flags);
    String terminal = linuxStat(pid, started, 'Z', finalThreads, flags);
    String reused = linuxStat(pid, reusedStart, 'Z', finalThreads, flags);
    String other = linuxStat(otherPid, started, 'Z', finalThreads, flags);
    String live = linuxStat(pid, started, 'S', finalThreads, flags);

    for (String replacement : List.of(terminal, reused, other, live, "malformed")) {
      Files.writeString(stat, initial, StandardCharsets.UTF_8);
      ProcessHandle handle =
          (ProcessHandle)
              Proxy.newProxyInstance(
                  ProcessHandle.class.getClassLoader(),
                  new Class<?>[] {ProcessHandle.class},
                  (_, method, _) ->
                      switch (method.getName()) {
                        case "pid" -> {
                          Files.writeString(stat, replacement, StandardCharsets.UTF_8);
                          yield pid;
                        }
                        case "isAlive" -> true;
                        default ->
                            throw new AssertionError("unexpected process observation: " + method);
                      });

      var observation = LspOperationObserver.ProcessExitObservation.observe(handle, original, stat);
      assertTrue(observation.aliveBefore() && observation.aliveAfter());
      assertEquals(initialThreads, observation.current().orElseThrow().threads());
      assertTrue(observation.group().isEmpty());
      assertEquals(replacement.equals(terminal), observation.isTerminated());
    }
  }

  @Test
  void requiresEveryTaskToHaveIrreversiblyEnteredExit() throws Exception {
    long pid = 123;
    long started = 456;
    long workerPid = 124;
    long workerStarted = 457;
    int threads = 2;
    long leaderFlags = 4228364;
    long workerFlags = 4195404;
    var original = new LspOperationObserver.LinuxProcess(pid, started, 'S', threads, leaderFlags);

    Path directory = temporary.resolve("task");
    Path leaderTask = directory.resolve(Long.toString(pid));
    Path workerTask = directory.resolve(Long.toString(workerPid));
    Path leaderStat = Files.createDirectories(leaderTask).resolve("stat");
    Path workerStat = Files.createDirectories(workerTask).resolve("stat");
    String leader = linuxStat(pid, started, 'Z', threads, leaderFlags);
    String worker = linuxStat(workerPid, workerStarted, 'R', threads, workerFlags);

    Files.writeString(leaderStat, leader, StandardCharsets.UTF_8);
    Files.writeString(workerStat, worker, StandardCharsets.UTF_8);

    var exiting = LspOperationObserver.LinuxThreadGroup.read(directory, original).orElseThrow();
    assertTrue(exiting.isTerminated(original));

    Path processStat = temporary.resolve("stat");
    Files.writeString(processStat, leader, StandardCharsets.UTF_8);
    ProcessHandle live =
        (ProcessHandle)
            Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(),
                new Class<?>[] {ProcessHandle.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "pid" -> pid;
                      case "isAlive" -> true;
                      default ->
                          throw new AssertionError("unexpected process observation: " + method);
                    });
    assertTrue(
        LspOperationObserver.ProcessExitObservation.observe(live, original, processStat)
            .isTerminated());

    String runningLeader = linuxStat(pid, started, 'R', threads, leaderFlags);
    Files.writeString(leaderStat, runningLeader, StandardCharsets.UTF_8);
    Files.writeString(processStat, runningLeader, StandardCharsets.UTF_8);
    var running = LspOperationObserver.ProcessExitObservation.observe(live, original, processStat);
    assertTrue(running.aliveBefore() && running.aliveAfter());
    assertTrue(running.group().orElseThrow().isTerminated(original));
    assertTrue(running.isTerminated());

    long exitingFlag = 4;
    int wrongCount = 3;
    for (String invalid :
        List.of(
            linuxStat(workerPid, workerStarted, 'R', threads, workerFlags & ~exitingFlag),
            linuxStat(workerPid, workerStarted, 'R', wrongCount, workerFlags),
            linuxStat(pid, workerStarted, 'R', threads, workerFlags),
            "malformed")) {
      Files.writeString(workerStat, invalid, StandardCharsets.UTF_8);
      var rejected = LspOperationObserver.LinuxThreadGroup.read(directory, original);
      assertTrue(rejected.isEmpty() || !rejected.orElseThrow().isTerminated(original));
      assertTrue(
          !LspOperationObserver.ProcessExitObservation.observe(live, original, processStat)
              .isTerminated());
    }

    Files.delete(workerStat);
    assertTrue(LspOperationObserver.LinuxThreadGroup.read(directory, original).isEmpty());
    Files.writeString(workerStat, worker, StandardCharsets.UTF_8);
    long reusedStart = 458;
    Files.writeString(
        leaderStat, linuxStat(pid, reusedStart, 'Z', threads, leaderFlags), StandardCharsets.UTF_8);
    assertTrue(
        !LspOperationObserver.LinuxThreadGroup.read(directory, original)
            .orElseThrow()
            .isTerminated(original));
  }

  @Test
  void rejectsIncompleteOrChangedThreadGroupEvidence() {
    long pid = 123;
    long started = 456;
    long workerPid = 124;
    long workerStarted = 457;
    long reusedStart = 458;
    int threads = 2;
    long exitingFlags = 4;

    var leader = new LspOperationObserver.LinuxProcess(pid, started, 'Z', threads, exitingFlags);
    var worker =
        new LspOperationObserver.LinuxProcess(workerPid, workerStarted, 'R', threads, exitingFlags);
    var reused =
        new LspOperationObserver.LinuxProcess(workerPid, reusedStart, 'R', threads, exitingFlags);
    var original = new LspOperationObserver.LinuxProcess(pid, started, 'S', threads, exitingFlags);
    var complete = List.of(leader, worker);

    assertTrue(
        !new LspOperationObserver.LinuxThreadGroup(complete, List.of(leader), leader)
            .isTerminated(original));
    assertTrue(
        !new LspOperationObserver.LinuxThreadGroup(complete, List.of(leader, reused), leader)
            .isTerminated(original));
    assertTrue(
        !new LspOperationObserver.LinuxThreadGroup(
                List.of(worker, worker), List.of(worker, worker), leader)
            .isTerminated(original));
    assertTrue(
        !new LspOperationObserver.LinuxThreadGroup(
                List.of(leader, leader), List.of(leader, leader), leader)
            .isTerminated(original));

    long liveFlags = 0;
    var liveLeader = new LspOperationObserver.LinuxProcess(pid, started, 'R', threads, liveFlags);
    assertTrue(
        !new LspOperationObserver.LinuxThreadGroup(complete, complete, liveLeader)
            .isTerminated(original));
  }

  @Test
  void recognizesAnExitingRunningLeaderOnlyWithItsCompletePinnedGroup() throws Exception {
    long pid = 1151225;
    long started = 208160736;
    long originalFlags = 4194560;
    long exitingFlags = 4195596;
    int originalThreads = 22;
    int singleThread = 1;
    var original =
        new LspOperationObserver.LinuxProcess(pid, started, 'S', originalThreads, originalFlags);

    Path processStat = temporary.resolve("stat");
    Path directory = Files.createDirectory(temporary.resolve("task"));
    Path leaderStat = Files.createDirectory(directory.resolve(Long.toString(pid))).resolve("stat");
    String exiting = linuxStat(pid, started, 'R', singleThread, exitingFlags);
    Files.writeString(processStat, exiting, StandardCharsets.UTF_8);
    Files.writeString(leaderStat, exiting, StandardCharsets.UTF_8);

    ProcessHandle live =
        (ProcessHandle)
            Proxy.newProxyInstance(
                ProcessHandle.class.getClassLoader(),
                new Class<?>[] {ProcessHandle.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "pid" -> pid;
                      case "isAlive" -> true;
                      default ->
                          throw new AssertionError("unexpected process observation: " + method);
                    });

    var observation =
        LspOperationObserver.ProcessExitObservation.observe(live, original, processStat);
    assertTrue(observation.aliveBefore() && observation.aliveAfter());
    assertTrue(observation.group().orElseThrow().isTerminated(original));
    assertTrue(observation.isTerminated());

    long exitingFlag = 4;
    long reusedStart = started + 1;
    long otherPid = pid + 1;
    int wrongThreads = 2;
    for (String invalid :
        List.of(
            linuxStat(pid, started, 'R', singleThread, exitingFlags & ~exitingFlag),
            linuxStat(pid, reusedStart, 'R', singleThread, exitingFlags),
            linuxStat(otherPid, started, 'R', singleThread, exitingFlags),
            linuxStat(pid, started, 'R', wrongThreads, exitingFlags),
            "malformed")) {
      Files.writeString(leaderStat, invalid, StandardCharsets.UTF_8);
      assertTrue(
          !LspOperationObserver.ProcessExitObservation.observe(live, original, processStat)
              .isTerminated());
    }

    Files.delete(leaderStat);
    assertTrue(
        !LspOperationObserver.ProcessExitObservation.observe(live, original, processStat)
            .isTerminated());
    Files.writeString(leaderStat, exiting, StandardCharsets.UTF_8);
    Files.writeString(
        processStat,
        linuxStat(pid, started, 'R', singleThread, originalFlags),
        StandardCharsets.UTF_8);
    assertTrue(
        !LspOperationObserver.ProcessExitObservation.observe(live, original, processStat)
            .isTerminated());
  }

  @Test
  void rereadsThePinnedTaskWithoutFollowingAReplacementInode() throws Exception {
    long pid = 123;
    long started = 456;
    long replacementStarted = 457;
    int threads = 1;
    long flags = 4;
    String taskName = Long.toString(pid);
    Path task = Files.createDirectory(temporary.resolve(taskName));
    Path stat = task.resolve("stat");

    Files.writeString(stat, linuxStat(pid, started, 'R', threads, flags), StandardCharsets.UTF_8);

    try (var pinned = new LspOperationObserver.LinuxTaskStats(List.of(task))) {
      int firstTask = 0;
      assertEquals('R', pinned.read(firstTask).state());
      Files.writeString(stat, linuxStat(pid, started, 'Z', threads, flags), StandardCharsets.UTF_8);
      assertEquals('Z', pinned.read(firstTask).state());

      Files.move(stat, task.resolve("old-stat"));
      Files.writeString(
          stat, linuxStat(pid, replacementStarted, 'S', threads, flags), StandardCharsets.UTF_8);
      assertEquals(started, pinned.read(firstTask).started());
      assertEquals('Z', pinned.read(firstTask).state());
    }
  }

  /// Builds proc's fields through starttime with explicit task identity, state and exit flags.
  private static String linuxStat(long pid, long started, char state, int threads, long flags) {
    int parentFields = 5;
    int accountingFields = 10;
    return pid
        + " (java) "
        + state
        + " "
        + "0 ".repeat(parentFields)
        + flags
        + " "
        + "0 ".repeat(accountingFields)
        + threads
        + " 0 "
        + started
        + " 0\n";
  }

  @Test
  void recognizesOnlyTheSameTerminatedLinuxProcess() throws Exception {
    String prefix = "123 (command ) with (parentheses)) ";
    String timings = " " + "0 ".repeat(16) + "1 0 456 0\n";
    var original = LspOperationObserver.LinuxProcess.parse(prefix + "S" + timings).orElseThrow();
    for (char state : new char[] {'Z', 'X'}) {
      var terminated =
          LspOperationObserver.LinuxProcess.parse(prefix + state + timings).orElseThrow();
      assertTrue(terminated.isTerminated(original));
    }
    for (char state : new char[] {'R', 'S', 'D', 'T', 't', 'I', '?'}) {
      var live = LspOperationObserver.LinuxProcess.parse(prefix + state + timings).orElseThrow();
      assertTrue(!live.isTerminated(original));
    }

    var reused =
        LspOperationObserver.LinuxProcess.parse(prefix + "Z" + timings.replace("456", "457"))
            .orElseThrow();
    var other =
        LspOperationObserver.LinuxProcess.parse((prefix + "Z" + timings).replace("123", "124"))
            .orElseThrow();
    assertTrue(!reused.isTerminated(original));
    assertTrue(!other.isTerminated(original));
    String liveThreads = (prefix + "Z" + timings).replace("1 0 456", "2 0 456");
    assertTrue(
        !LspOperationObserver.LinuxProcess.parse(liveThreads).orElseThrow().isTerminated(original));

    for (String invalid :
        List.of(
            "",
            "123 command Z",
            "123 () Z",
            "abc (command) Z" + timings,
            "123 (command) ZZ" + timings,
            prefix + "Z" + timings.replace("456", "bad"),
            prefix + "Z" + timings.replace("456", "0"))) {
      assertTrue(LspOperationObserver.LinuxProcess.parse(invalid).isEmpty());
    }
    assertTrue(LspOperationObserver.LinuxProcess.read(temporary.resolve("missing-stat")).isEmpty());
    assertTrue(LspOperationObserver.LinuxProcess.read(temporary).isEmpty());
  }

  @Test
  void acceptsTerminalDisconnectBeforeAnAuthorizedStopFinishes() throws Exception {
    disconnectWhileAuthorizedStopIsHeld(true);
  }

  @Test
  void refusesTerminalDisconnectWhileAnAuthorizedStopIsHeldPastTheBound() throws Exception {
    disconnectWhileAuthorizedStopIsHeld(false);
  }

  /// Detaches while the real stop is suspended, so the child cannot exit before the disconnect.
  private void disconnectWhileAuthorizedStopIsHeld(boolean finishStop) throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String classpath =
        System.getProperty("assembly.observerRuntimeClasspath") + File.pathSeparator + classes;
    var launch = shutdownLaunch(temporary, executable, classpath, "shutdown-race");

    int signalCount = 1;
    var stopping = new CountDownLatch(signalCount);
    var release = new CountDownLatch(signalCount);
    Runnable stopHook =
        () -> {
          stopping.countDown();
          try {
            if (!release.await(TIMEOUT.toMillis() * 3, TimeUnit.MILLISECONDS)) {
              throw new IllegalStateException("stop control timed out");
            }
          } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(failure);
          }
        };

    boolean observeEffects = false;
    boolean automaticChildren = false;
    boolean holdCompileChild = false;
    try (var observer =
        new LspOperationObserver(
            launch.front(),
            temporary,
            TIMEOUT,
            launch.descendants(),
            observeEffects,
            automaticChildren,
            holdCompileChild,
            stopHook)) {
      var child = observer.awaitChild();
      child.expectFrontTermination();
      child.release();
      int proceedSignal = 1;
      observer.process().getOutputStream().write(proceedSignal);
      observer.process().getOutputStream().flush();
      try {
        assertTrue(stopping.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        var disconnected = new CountDownLatch(1);
        var outcome = child.disconnect(disconnected::countDown);
        assertTrue(disconnected.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        var handle = ProcessHandle.of(child.pid()).orElseThrow();
        assertTrue(handle.isAlive());
        if (finishStop) {
          release.countDown();
          assertEquals(List.of(), outcome.get(TIMEOUT.toSeconds() * 2, TimeUnit.SECONDS));
          assertFalse(handle.isAlive());
        } else {
          var failure =
              assertThrows(
                  ExecutionException.class,
                  () -> outcome.get(TIMEOUT.toSeconds() * 2, TimeUnit.SECONDS));
          assertTrue(failure.getCause() instanceof IOException);
          assertTrue(
              failure
                  .getCause()
                  .getMessage()
                  .startsWith("stopped descendant process exit timed out"),
              failure.getCause().toString());
          assertTrue(handle.isAlive());
        }
      } finally {
        release.countDown();
      }
    }
  }

  @Test
  void acceptsOnlyTheExpectedCompilerReturnShape() throws Exception {
    byte[] code = {0x2a, (byte) 0xb6, 0, 1, 0x2b, 0x2c, (byte) 0xb6, 0, 2, (byte) 0xb0};
    assertEquals(9, LspOperationObserver.editorCompileReturnIndex(code));

    code[6] = (byte) 0xb8;
    assertThrows(IOException.class, () -> LspOperationObserver.editorCompileReturnIndex(code));
    assertThrows(
        IOException.class, () -> LspOperationObserver.editorCompileReturnIndex(new byte[21]));
  }

  @Test
  void namesEveryThreadWhenTheHeldWorkerWasNotInterrupted() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(WaitingTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    List<String> command = List.of(executable, "-cp", classes, HeldTarget.class.getName());
    try (var observer = new LspOperationObserver(command, temporary, TIMEOUT)) {
      observer.holdNextEntryTo(HeldTarget.class.getName(), "compile");
      observer.process().getOutputStream().write(1);
      observer.process().getOutputStream().flush();
      var held = observer.awaitHeldCompile();
      int suspendCount = held.suspendCount();
      assertTrue(suspendCount > 0);
      var everyThread = observer.observedThreads();

      var failure = assertThrows(IOException.class, observer::requireHeldCompileInterrupted);

      assertTrue(held.isSuspended());
      assertEquals(suspendCount, held.suspendCount());
      String message = failure.getMessage();
      assertTrue(message.startsWith("held editor compiler worker was not interrupted\n"), message);
      assertTrue(message.contains("held thread: held-worker, tid="), message);
      assertTrue(message.contains(", debuggerId=" + held.uniqueID() + ","), message);
      assertTrue(message.contains("interrupted=false"), message);
      assertTrue(
          message.contains("held compile: " + HeldTarget.class.getName() + "#compile:"), message);
      assertTrue(
          message.contains("held task: generation=3, scheduler generation=5, state=NEW\n"),
          message);

      var names = new ArrayList<String>();
      var debuggerIds = new ArrayList<String>();
      for (String line : message.split("\n")) {
        if (line.startsWith("  ")) {
          names.add(line.strip().split(", tid=")[0]);
          debuggerIds.add(line.split("debuggerId=")[1].split(",")[0]);
        }
      }
      for (var thread : everyThread) {
        assertTrue(debuggerIds.contains(Long.toString(thread.uniqueID())), message);
      }
      for (String expected :
          List.of("main", "held-worker", "Reference Handler", "Finalizer", "Signal Dispatcher")) {
        assertTrue(names.contains(expected), message);
      }
      assertEquals(names.stream().sorted().toList(), names, message);
    }
  }

  /// Runs a task under a scheduler lookalike on a thread the test holds at a breakpoint.
  public static final class HeldTarget {
    private HeldTarget() {}

    public static void main(String[] args) throws Exception {
      System.in.read();
      var scheduler = new CompileScheduler();
      scheduler.generation = 5;
      var worker = new Thread(scheduler.new CompileTask(3, HeldTarget::compile), "held-worker");
      worker.start();
      worker.join();
      // Stays alive so a wrongly resumed worker shows as a changed suspend count, not a lost VM.
      System.in.read();
    }

    static String compile() {
      return "compiled";
    }
  }

  /// Shares the name and fields of the real scheduler's task so a dump can identify it.
  static final class CompileScheduler {
    long generation;

    final class CompileTask extends java.util.concurrent.FutureTask<String> {
      private final long generation;

      CompileTask(long generation, java.util.concurrent.Callable<String> compile) {
        super(compile);
        this.generation = generation;
      }

      /// Uses the enclosing scheduler, as the real task does, so the compiler keeps the link to it.
      boolean current() {
        return generation == CompileScheduler.this.generation;
      }
    }
  }

  /// The worker is interrupted before it reaches the hold, so the debugger agent takes the
  /// interrupt out of its flag while reporting the breakpoint and keeps it until the worker
  /// resumes.
  @Test
  @Timeout(20)
  void acceptsACancellationThatInterruptedTheWorkerBeforeItsHold() throws Exception {
    assertEquals(Optional.empty(), checkCancelled("before"));
  }

  @Test
  @Timeout(20)
  void acceptsACancellationThatInterruptsTheHeldWorker() throws Exception {
    assertEquals(Optional.empty(), checkCancelled("cancel"));
  }

  @Test
  @Timeout(20)
  void refusesACancellationThatDoesNotInterrupt() throws Exception {
    requireRefused(checkCancelled("keep").orElseThrow(), "none");
  }

  @Test
  @Timeout(20)
  void refusesAnInterruptThatNoCancellationIssued() throws Exception {
    requireRefused(checkCancelled("direct").orElseThrow(), "none");
  }

  /// A pooled worker keeps its thread across tasks, so an earlier task's cancellation is no
  /// evidence for the task it now runs.
  @Test
  @Timeout(20)
  void refusesTheCancellationOfAnEarlierTaskOnTheSameWorker() throws Exception {
    requireRefused(
        checkCancelled("earlier").orElseThrow(), "the held worker by cancelling another task");
  }

  private static void requireRefused(IOException failure, String interrupts) {
    String message = failure.getMessage();
    assertTrue(message.startsWith("held editor compiler worker was not interrupted\n"), message);
    assertTrue(message.contains("\ncancellation interrupts: " + interrupts + "\n"), message);
  }

  /// Holds the target's worker at its compile, lets the target act as the mode says, and runs the
  /// check, which must leave the worker suspended exactly as the hold left it.
  private Optional<IOException> checkCancelled(String mode) throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(CancelledTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    List<String> command =
        List.of(executable, "-cp", classes, CancelledTarget.class.getName(), mode);
    try (var observer = new LspOperationObserver(command, temporary, TIMEOUT)) {
      observer.holdNextEntryTo(CancelledTarget.class.getName(), "compile");
      var input = observer.process().getOutputStream();
      input.write(1);
      input.flush();
      var held = observer.awaitHeldCompile();
      int suspendCount = held.suspendCount();

      if (CancelledTarget.AFTER_HOLD.contains(mode)) {
        input.write(1);
        input.flush();
        assertEquals("done", observer.process().inputReader(StandardCharsets.UTF_8).readLine());
      }
      Optional<IOException> failure = Optional.empty();
      try {
        observer.requireHeldCompileInterrupted();
      } catch (IOException refused) {
        failure = Optional.of(refused);
      }

      assertTrue(held.isSuspended());
      assertEquals(suspendCount, held.suspendCount());
      return failure;
    }
  }

  /// Runs a held task on its own worker and interrupts that worker, or not, as its argument says:
  /// before the hold, after it, or through an earlier task the same worker ran.
  public static final class CancelledTarget {
    static final List<String> AFTER_HOLD = List.of("cancel", "keep", "direct");

    private CancelledTarget() {}

    public static void main(String[] args) throws Exception {
      String mode = args[0];
      System.in.read();

      var started = new CountDownLatch(1);
      var earlier = new FutureTask<String>(() -> awaitInterrupt(started));
      var held =
          new FutureTask<String>(
              () -> mode.equals("before") ? awaitInterrupt(started) + compile() : compile());
      Runnable work = mode.equals("earlier") ? () -> runAfter(earlier, held) : held;
      var worker = new Thread(work, "held-worker");
      worker.start();

      switch (mode) {
        case "before" -> cancelWhenStarted(started, held);
        case "earlier" -> cancelWhenStarted(started, earlier);
        default -> interruptAfterHold(mode, held, worker);
      }
      worker.join();
    }

    private static void runAfter(FutureTask<String> earlier, FutureTask<String> held) {
      earlier.run();
      Thread.interrupted();
      held.run();
    }

    private static void cancelWhenStarted(CountDownLatch started, FutureTask<String> task)
        throws InterruptedException {
      started.await();
      task.cancel(true);
    }

    private static void interruptAfterHold(String mode, FutureTask<String> held, Thread worker)
        throws IOException {
      System.in.read();
      switch (mode) {
        case "cancel" -> held.cancel(true);
        case "keep" -> held.cancel(false);
        case "direct" -> worker.interrupt();
        default -> throw new IllegalArgumentException(mode);
      }
      System.out.println("done");
      System.out.flush();
    }

    private static String awaitInterrupt(CountDownLatch started) {
      started.countDown();
      while (!Thread.currentThread().isInterrupted()) {
        Thread.onSpinWait();
      }
      return "";
    }

    static String compile() {
      return "compiled";
    }
  }

  /// When the target begins to exit, the debugger agent releases every thread it suspended before
  /// it reports the target's death, so a caller of `Thread.interrupt` stopped then has no readable
  /// stack. A server ends that way after the check: its executors wake their idle workers to end
  /// them while it exits. The test holds the worker once more, which keeps the exit from finishing
  /// after the release, and holds the caller's mirror, which JDI locks to read its frames, until
  /// the release has happened.
  @Test
  @Timeout(20)
  void readsNoInterruptingCallerAfterTheCheck() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(ExitingTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    List<String> command = List.of(executable, "-cp", classes, ExitingTarget.class.getName());
    try (var observer = new LspOperationObserver(command, temporary, TIMEOUT)) {
      observer.holdNextEntryTo(ExitingTarget.class.getName(), "compile");
      var input = observer.process().getOutputStream();
      var output = observer.process().inputReader(StandardCharsets.UTF_8);
      step(input);
      var held = observer.awaitHeldCompile();
      step(input);
      assertEquals("cancelled", output.readLine());
      observer.requireHeldCompileInterrupted();

      // The second hold keeps the worker inside its breakpoint report after the exit releases the
      // hold of its event, and the exit cannot finish while a report is unfinished.
      held.suspend();
      var late = observedThread(observer, "late-interrupter");
      observedThread(observer, "resume-witness").suspend();
      var lines = new ArrayList<String>();

      synchronized (late) {
        step(input);
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (late.suspendCount() == 0 && !output.ready()) {
          assertTrue(
              System.nanoTime() - deadline < 0, "the late interrupt neither stopped nor finished");
          Thread.onSpinWait();
        }

        // The witness prints only once the exit has released the threads the debugger suspended.
        step(input);
        while (lines.isEmpty() || !lines.getLast().equals("resumed")) {
          lines.add(output.readLine());
        }
      }

      // The exit released the hold of the worker's event, and this releases the test's own.
      held.resume();
      assertEquals(List.of(), observer.entries());
      assertEquals(List.of("interrupted", "resumed"), lines);
    }
  }

  private static ThreadReference observedThread(LspOperationObserver observer, String name) {
    return observer.observedThreads().stream()
        .filter(thread -> thread.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static void step(OutputStream input) throws IOException {
    input.write(1);
    input.flush();
  }

  /// Holds a cancelled task's worker, interrupts an idle thread when told to after the check, and
  /// then exits, with a witness that prints once the exit has released the threads it suspended.
  public static final class ExitingTarget {
    private ExitingTarget() {}

    public static void main(String[] args) throws Exception {
      System.in.read();
      var held = new FutureTask<String>(ExitingTarget::compile);
      var interrupting = new CountDownLatch(1);
      var exiting = new CountDownLatch(1);
      var idle = Thread.ofPlatform().daemon().name("idle").start(LockSupport::park);
      Thread.ofPlatform()
          .daemon()
          .name("late-interrupter")
          .start(() -> interrupt(interrupting, idle));
      Thread.ofPlatform().daemon().name("resume-witness").start(() -> announce(exiting));
      new Thread(held, "held-worker").start();

      System.in.read();
      held.cancel(true);
      print("cancelled");
      System.in.read();
      interrupting.countDown();
      System.in.read();
      exiting.countDown();
      System.exit(0);
    }

    private static void interrupt(CountDownLatch interrupting, Thread idle) {
      await(interrupting);
      idle.interrupt();
      print("interrupted");
    }

    private static void announce(CountDownLatch exiting) {
      await(exiting);
      print("resumed");
    }

    private static void await(CountDownLatch latch) {
      try {
        latch.await();
      } catch (InterruptedException failure) {
        throw new IllegalStateException(failure);
      }
    }

    private static void print(String line) {
      System.out.println(line);
      System.out.flush();
    }

    static String compile() {
      return "compiled";
    }
  }

  @Test
  void refusesAChildThatCannotBeStarted() {
    assertThrows(
        IOException.class,
        () ->
            new LspOperationObserver(
                List.of(temporary.resolve("missing-java").toString()), temporary, TIMEOUT));
  }

  @Test
  void refusesUnexpectedTargetLoss() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(WaitingTarget.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    List<String> command = List.of(executable, "-cp", classes, WaitingTarget.class.getName());
    try (var observer = new LspOperationObserver(command, temporary, TIMEOUT)) {
      observer.process().destroyForcibly();
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertThrows(IOException.class, observer::entries);
    }
  }

  @Test
  void holdsThreeRealChildrenAtEntryAndCorrelatesEachReturnedProcess() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    var permitted = new ArrayList<List<String>>();
    for (int index = 0; index < 3; index++) {
      permitted.add(
          List.of(
              executable,
              "-cp",
              classes,
              EntryChild.class.getName(),
              temporary.resolve("entry-" + index).toString()));
    }
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            Front.class.getName() + "#main", EntryChild.class.getName(), permitted);
    List<String> front =
        List.of(
            executable,
            "-cp",
            classes,
            Front.class.getName(),
            temporary.toString(),
            "3",
            EntryChild.class.getName(),
            "normal");

    try (var observer = new LspOperationObserver(front, temporary, TIMEOUT, descendants)) {
      var output = observer.process().inputReader(StandardCharsets.UTF_8);
      var pids = new ArrayList<Long>();
      var held = new ArrayList<LspOperationObserver.Child>();
      for (int index = 0; index < 3; index++) {
        var child = observer.awaitChild();
        assertEquals(child.pid(), Long.parseLong(output.readLine()));
        assertTrue(ProcessHandle.of(child.pid()).orElseThrow().isAlive());
        assertTrue(
            !Files.exists(temporary.resolve("entry-" + index)), "main executed before release");
        pids.add(child.pid());
        held.add(child);
        if (index == 1 || index == 2) {
          for (var waiting : held) {
            waiting.release();
          }
          held.clear();
        }
      }

      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
      assertEquals(List.of(), observer.entries());
      assertEquals(3, pids.stream().distinct().count());
      for (int index = 0; index < 3; index++) {
        assertEquals("entered", Files.readString(temporary.resolve("entry-" + index)));
        assertTrue(ProcessHandle.of(pids.get(index)).isEmpty());
      }
    }
  }

  @Test
  @Timeout(20)
  void countsOnlyTheObservationRequestAtASharedLocation() throws Exception {
    String type = "org.assemblyengine.engine.apply.Verifier";
    // Compile into the temporary target classpath so the test exercises JDI without engine inputs.
    Path source = temporary.resolve("Verifier.java");
    Files.writeString(
        source,
        """
        package org.assemblyengine.engine.apply;
        public final class Verifier {
          public static void main(String[] args) throws Exception {
            System.in.read();
            verify();
            Thread.ofVirtual().start(Verifier::verify).join();
            verify();
          }
          static void verify() {}
        }
        """);
    assertEquals(
        0,
        ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-d", temporary.toString(), source.toString()));
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var command = List.of(java, "-cp", temporary.toString(), type);
    try (var observer = new LspOperationObserver(command, temporary, TIMEOUT)) {
      observer.holdNextEntryTo(type, "verify");
      step(observer.process().getOutputStream());
      var held = observer.awaitHeldCompile();
      assertTrue(held.isSuspended());
      held.resume();

      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
      String entry = type + "#verify";
      assertEquals(List.of(entry, entry + "@virtual", entry), observer.entries());
    }
  }

  @Test
  @Timeout(20)
  void preservesVmOrderAndLaunchOrderWhenChildrenFinishInReverse() throws Exception {
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(TraceFront.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    var front = List.of(java, "-cp", classes, TraceFront.class.getName());
    var children =
        new LspOperationObserver.DescendantLaunch(
            TraceFront.class.getName() + "#main",
            TraceChild.class.getName(),
            List.of(traceCommand(java, classes, "first"), traceCommand(java, classes, "second")));

    try (var observer = new LspOperationObserver(front, temporary, TIMEOUT, children, true)) {
      var first = observer.awaitChild();
      var second = observer.awaitChild();
      second.release();
      assertEquals(
          List.of(
              "child: site write second",
              "child: site write second",
              "child: site write second-last"),
          second.entries());
      assertFalse(Files.exists(temporary.resolve("first")));
      first.release();

      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
      assertEquals(
          List.of(
              "front: site write front-first",
              "front: site write front-last",
              "child: site write first",
              "child: site write first",
              "child: site write first-last",
              "child: site write second",
              "child: site write second",
              "child: site write second-last"),
          observer.entries());
    }
  }

  private static List<String> traceCommand(String java, String classes, String name) {
    return List.of(java, "-cp", classes, TraceChild.class.getName(), name, name + "-last");
  }

  public static final class TraceFront {
    public static void main(String[] args) throws Exception {
      writeWitness("front-first");
      String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      String classes = System.getProperty("java.class.path");
      Process first =
          new ProcessBuilder(new ArrayList<>(traceCommand(java, classes, "first"))).start();
      Process second =
          new ProcessBuilder(new ArrayList<>(traceCommand(java, classes, "second"))).start();
      if (second.waitFor() != 0 || first.waitFor() != 0) {
        throw new IOException("child trace did not finish");
      }
      writeWitness("front-last");
    }
  }

  public static final class TraceChild {
    public static void main(String[] args) throws IOException {
      writeWitness(args[0]);
      writeWitness(args[0]);
      writeWitness(args[1]);
    }
  }

  private static void writeWitness(String name) throws IOException {
    try (var output = new FileOutputStream(name)) {
      output.write(1);
    }
  }

  @Test
  void refusesAnUnexpectedCompleteLaunchShape() throws Exception {
    try (var observer = observe("wrong-shape", EntryChild.class.getName())) {
      IOException failure = assertThrows(IOException.class, observer::entries);
      assertTrue(failure.getCause().getMessage().contains("unexpected child command"));
      assertTrue(!Files.exists(temporary.resolve("entry-0")));
    }
  }

  @Test
  void refusesUnrelatedCallersEvenWithAnAllowedCommand() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    var command =
        List.of(
            executable,
            "-cp",
            classes,
            EntryChild.class.getName(),
            temporary.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            "other.Launcher#start", EntryChild.class.getName(), List.of(command));
    var front =
        List.of(
            executable,
            "-cp",
            classes,
            Front.class.getName(),
            temporary.toString(),
            "1",
            EntryChild.class.getName(),
            "normal");
    try (var observer = new LspOperationObserver(front, temporary, TIMEOUT, descendants)) {
      IOException failure = assertThrows(IOException.class, observer::entries);
      assertTrue(failure.getCause().getMessage().contains("unexpected process launch caller"));
    }
  }

  @Test
  @Timeout(20)
  void boundsMissingAttachment() throws Exception {
    try (var observer = observe("missing-attach", EntryChild.class.getName())) {
      assertThrows(IOException.class, observer::awaitChild);
      assertThrows(IOException.class, observer::entries);
    }
  }

  @Test
  void refusesUnexpectedDescendantLossAfterItsActualEntryEvent() throws Exception {
    try (var observer = observe("normal", EntryChild.class.getName())) {
      var child = observer.awaitChild();
      ProcessHandle.of(child.pid()).orElseThrow().destroyForcibly();
      ProcessHandle.of(child.pid()).ifPresent(handle -> handle.onExit().join());
      assertThrows(IOException.class, child::expectFrontTermination);
      assertThrows(IOException.class, child::entries);
    }
  }

  @Test
  void refusesAParentTerminationFromAnUnrelatedCaller() throws Exception {
    try (var observer = observe("parent-kill", WaitingTarget.class.getName())) {
      var child = observer.awaitChild();
      child.expectFrontTermination();
      child.release();
      observer.process().getOutputStream().write(1);
      observer.process().getOutputStream().flush();
      IOException failure = assertThrows(IOException.class, observer::entries);
      assertTrue(failure.getCause().getMessage().contains("unexpected descendant termination"));
    }
  }

  @Test
  @Timeout(20)
  void authorizesTwoReturnedChildrenBeforeTheFrontStopsEither() throws Exception {
    var launch = manualStopLaunch();
    try (var observer =
        new LspOperationObserver(launch.front(), temporary, TIMEOUT, launch.descendants())) {
      var first = releaseForFrontStop(observer);
      var second = releaseForFrontStop(observer);
      var firstHandle = ProcessHandle.of(first.pid()).orElseThrow();
      var secondHandle = ProcessHandle.of(second.pid()).orElseThrow();

      step(observer.process().getOutputStream());
      assertEquals(List.of(), second.entries());
      assertFalse(secondHandle.isAlive());
      assertTrue(firstHandle.isAlive());

      step(observer.process().getOutputStream());
      assertEquals(List.of(), observer.entries());
      assertFalse(firstHandle.isAlive());
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
    }
  }

  @Test
  @Timeout(20)
  void refusesToStopTheSiblingOfAnAuthorizedChild() throws Exception {
    var launch = manualStopLaunch();
    ProcessHandle first;
    ProcessHandle second;
    try (var observer =
        new LspOperationObserver(launch.front(), temporary, TIMEOUT, launch.descendants())) {
      first = ProcessHandle.of(releaseForFrontStop(observer).pid()).orElseThrow();
      var sibling = observer.awaitChild();
      second = ProcessHandle.of(sibling.pid()).orElseThrow();
      sibling.release();

      step(observer.process().getOutputStream());
      IOException failure = assertThrows(IOException.class, observer::entries);
      assertEquals("unexpected descendant termination intent", failure.getCause().getMessage());
      assertTrue(first.isAlive());
      assertTrue(second.isAlive());
    }
    assertFalse(first.isAlive());
    assertFalse(second.isAlive());
  }

  private ShutdownLaunch manualStopLaunch() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String classpath =
        System.getProperty("assembly.observerRuntimeClasspath") + File.pathSeparator + classes;
    return shutdownLaunch(temporary, executable, classpath, "manual-stops", 2);
  }

  static void concurrentFailureDuringShutdown(Path temporary, boolean automatic, boolean unrelated)
      throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String serveClasses =
        Path.of(System.getProperty("assembly.engineDir"), "serve/build/classes/java/main")
            .toAbsolutePath()
            .toString();
    String canonicalClasses =
        Path.of(System.getProperty("assembly.engineDir"), "canonical-json/build/classes/java/main")
            .toAbsolutePath()
            .toString();
    String classpath =
        serveClasses
            + java.io.File.pathSeparator
            + canonicalClasses
            + java.io.File.pathSeparator
            + classes;

    String mode = unrelated ? "shutdown-race-unrelated" : "shutdown-race";
    var launch = shutdownLaunch(temporary, executable, classpath, mode);

    try (var observer =
        new LspOperationObserver(
            launch.front(), temporary, TIMEOUT, launch.descendants(), false, automatic)) {
      if (!automatic) {
        var held = observer.awaitChild();
        held.expectFrontTermination();
        held.release();
      }

      long deadline = System.nanoTime() + TIMEOUT.toNanos();
      while (!Files.exists(temporary.resolve("entry-0")) && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      assertTrue(Files.exists(temporary.resolve("entry-0")));
      observer.process().getOutputStream().write(1);
      observer.process().getOutputStream().flush();

      if (unrelated) {
        IOException failure = assertThrows(IOException.class, observer::entries);
        assertTrue(failure.getCause().getMessage().contains("unexpected descendant termination"));
        return;
      }
      assertEquals(List.of(), observer.entries());
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(
          0,
          observer.process().exitValue(),
          new String(observer.process().getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  private record ShutdownLaunch(
      List<String> front, LspOperationObserver.DescendantLaunch descendants) {}

  private static ShutdownLaunch shutdownLaunch(
      Path temporary, String executable, String classpath, String mode) {
    return shutdownLaunch(temporary, executable, classpath, mode, 1);
  }

  private static ShutdownLaunch shutdownLaunch(
      Path temporary, String executable, String classpath, String mode, int count) {
    var children = new ArrayList<List<String>>();
    for (int index = 0; index < count; index++) {
      children.add(
          List.of(
              executable,
              "-cp",
              classpath,
              WaitingTarget.class.getName(),
              temporary.resolve("entry-" + index).toString()));
    }
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            Front.class.getName() + "#main", WaitingTarget.class.getName(), children);
    var front =
        List.of(
            executable,
            "-cp",
            classpath,
            Front.class.getName(),
            temporary.toString(),
            Integer.toString(count),
            WaitingTarget.class.getName(),
            mode);
    return new ShutdownLaunch(front, descendants);
  }

  static void daemonStopDuringShutdown(Path temporary) throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String engine = System.getProperty("assembly.engineDir");
    String classpath =
        Path.of(engine, "serve/build/classes/java/main")
            + java.io.File.pathSeparator
            + Path.of(engine, "canonical-json/build/classes/java/main")
            + java.io.File.pathSeparator
            + classes;
    var launch = shutdownLaunch(temporary, executable, classpath, "shutdown-daemon");
    var stopped = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    try (var observer =
        new LspOperationObserver(
            launch.front(),
            temporary,
            TIMEOUT,
            launch.descendants(),
            false,
            true,
            false,
            () -> {
              stopped.countDown();
              try {
                if (!release.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                  throw new IllegalStateException("stop control timed out");
                }
              } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
              }
            })) {
      try {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!Files.exists(temporary.resolve("entry-0")) && System.nanoTime() < deadline) {
          Thread.sleep(10);
        }
        assertTrue(Files.exists(temporary.resolve("entry-0")));
        observer.process().getOutputStream().write(1);
        observer.process().getOutputStream().flush();
        assertTrue(stopped.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        observer.process().getOutputStream().write(1);
        observer.process().getOutputStream().flush();
        Thread.sleep(500);
        assertTrue(
            !Files.exists(temporary.resolve("shutdown")),
            "front exited while stop was being inspected");
      } finally {
        release.countDown();
      }
      assertEquals(List.of(), observer.entries());
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
    }
  }

  @Test
  @Timeout(20)
  void observesAutomaticEntryBeforeAllowingAFrontStop() throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String classpath =
        System.getProperty("assembly.observerRuntimeClasspath") + File.pathSeparator + classes;
    String main = WaitingTarget.class.getName();
    var command =
        List.of(executable, "-cp", classpath, main, temporary.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            Front.class.getName() + "#main", main, List.of(command));
    var front =
        List.of(
            executable,
            "-cp",
            classpath,
            Front.class.getName(),
            temporary.toString(),
            "1",
            main,
            "shutdown-race");

    var preparing = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var stopping = new CountDownLatch(1);
    var probe =
        new LspOperationObserver.PrepareProbe(
            main,
            _ -> {
              preparing.countDown();
              try {
                if (!release.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
                  throw new IllegalStateException("main class prepare was not released");
                }
              } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
              }
            },
            () -> {});
    var controls =
        new LspOperationObserver.ObservationControls(
            false, true, false, stopping::countDown, probe);
    try (var observer =
        new LspOperationObserver(front, temporary, TIMEOUT, descendants, controls)) {
      try {
        assertTrue(preparing.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
        observer.process().getOutputStream().write(1);
        observer.process().getOutputStream().flush();
        assertFalse(stopping.await(1, TimeUnit.SECONDS), "stop was authorized before main entry");
      } finally {
        release.countDown();
      }
      assertEquals(List.of(), observer.entries());
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
      assertEquals(0, stopping.getCount(), "front stop was not observed");
    }
  }

  @Test
  void defersAnAuthorizedStopUntilChildClassPrepareIsHandled() throws Exception {
    stopDuringChildObservation(ChildObservation.PREPARE);
  }

  @Test
  void classifiesAnEffectEntryBeforeAnAuthorizedStopKillsTheChild() throws Exception {
    stopDuringChildObservation(ChildObservation.EFFECT);
  }

  @Test
  void refusesAChildLostWhileItsEffectEntryIsClassified() throws Exception {
    stopDuringChildObservation(ChildObservation.KILL_EFFECT);
  }

  @Test
  void refusesDetachedChildStillAliveAfterStopAuthorization() throws Exception {
    stopDuringChildObservation(ChildObservation.DETACH);
  }

  /// Selects the suspended child observation and its expected terminal outcome.
  private enum ChildObservation {
    PREPARE,
    EFFECT,
    KILL_EFFECT,
    DETACH
  }

  /// Kills a child only after its collector holds the selected real JDI event.
  private void stopDuringChildObservation(ChildObservation observation) throws Exception {
    var race = new ChildStopRace(observation);
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    String classpath =
        System.getProperty("assembly.observerRuntimeClasspath") + File.pathSeparator + classes;

    var command =
        List.of(
            executable,
            "-cp",
            classpath,
            LateTarget.class.getName(),
            temporary.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            Front.class.getName() + "#main", LateTarget.class.getName(), List.of(command));
    var front =
        List.of(
            executable,
            "-cp",
            classpath,
            Front.class.getName(),
            temporary.toString(),
            "1",
            LateTarget.class.getName(),
            race.queuedEffect() ? "effect-race" : "prepare-race");

    try (var observer =
        new LspOperationObserver(front, temporary, TIMEOUT, descendants, race.controls())) {
      long childPid =
          Long.parseLong(observer.process().inputReader(StandardCharsets.UTF_8).readLine());
      var held = race.detaches() ? releaseForFrontStop(observer) : null;
      step(observer.process().getOutputStream());
      try {
        race.awaitObservation();
        if (observation == ChildObservation.KILL_EFFECT) {
          verifyLossDuringEffect(observer, race, childPid);
          return;
        }
        race.authorizeStop(observer.process());
        if (race.detaches()) {
          IOException failure =
              assertThrows(IOException.class, Objects.requireNonNull(held)::entries);
          assertTrue(failure.getCause() instanceof VMDisconnectedException);
          assertTrue(ProcessHandle.of(childPid).orElseThrow().isAlive());
          return;
        }
        ProcessHandle.of(childPid)
            .orElseThrow()
            .onExit()
            .get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
      } finally {
        race.release();
      }
      verifyStoppedTrace(observer.entries(), race.queuedEffect());
      assertTrue(observer.process().waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
      assertEquals(0, observer.process().exitValue());
    }
  }

  private static LspOperationObserver.Child releaseForFrontStop(LspOperationObserver observer)
      throws Exception {
    var child = observer.awaitChild();
    child.expectFrontTermination();
    child.release();
    return child;
  }

  private void verifyLossDuringEffect(
      LspOperationObserver observer, ChildStopRace race, long childPid) throws Exception {
    var lost = ProcessHandle.of(childPid).orElseThrow();
    lost.destroyForcibly();
    lost.onExit().get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    race.observation.release();
    IOException failure = assertThrows(IOException.class, () -> awaitChildFailure(observer));
    assertEquals("descendant lifecycle failed", failure.getMessage());
    assertEquals("cannot classify effect entry", failure.getCause().getMessage());
    assertTrue(failure.getCause().getCause() instanceof VMDisconnectedException);
    assertFalse(Files.exists(temporary.resolve("forbidden")));
  }

  private void verifyStoppedTrace(List<String> entries, boolean queuedEffect) {
    if (queuedEffect) {
      assertEquals(List.of("child: site write " + temporary.resolve("forbidden")), entries);
      assertFalse(Files.exists(temporary.resolve("forbidden")));
    } else {
      assertEquals(List.of(), entries);
    }
  }

  private static final class ChildStopRace {
    private final ChildObservation mode;
    private final PausedEvent observation = new PausedEvent("prepare");
    private final PausedEvent stop = new PausedEvent("stop");

    ChildStopRace(ChildObservation mode) {
      this.mode = mode;
    }

    boolean queuedEffect() {
      return mode == ChildObservation.EFFECT || mode == ChildObservation.KILL_EFFECT;
    }

    boolean detaches() {
      return mode == ChildObservation.DETACH;
    }

    LspOperationObserver.ObservationControls controls() {
      var probe =
          new LspOperationObserver.PrepareProbe(
              LatePrepared.class.getName(),
              target -> {
                if (!queuedEffect()) {
                  observation.pause();
                }
                if (detaches()) {
                  target.dispose();
                }
              },
              queuedEffect() ? observation::pause : () -> {});
      Runnable stopHook = detaches() ? stop::pause : stop.arrived::countDown;
      return new LspOperationObserver.ObservationControls(
          queuedEffect(), !detaches(), false, stopHook, probe);
    }

    void awaitObservation() throws InterruptedException {
      assertTrue(observation.arrived.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS));
    }

    void authorizeStop(Process front) throws Exception {
      step(front.getOutputStream());
      assertFalse(
          stop.arrived.await(1, TimeUnit.SECONDS),
          "stop was authorized while a child event was being handled");
      observation.release();
      assertTrue(
          stop.arrived.await(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS),
          "front did not reach stop");
    }

    void release() {
      observation.release();
      stop.release();
    }
  }

  private static final class PausedEvent {
    private final String name;
    private final CountDownLatch arrived = new CountDownLatch(1);
    private final CountDownLatch proceed = new CountDownLatch(1);

    PausedEvent(String name) {
      this.name = name;
    }

    void pause() {
      arrived.countDown();
      try {
        if (!proceed.await(TIMEOUT.toMillis() * 3, TimeUnit.MILLISECONDS)) {
          throw new IllegalStateException(name + " control timed out");
        }
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(failure);
      }
    }

    void release() {
      proceed.countDown();
    }
  }

  /// Returns only by throwing the first failure of a descendant lifecycle, or when none arrives in
  /// time.
  private static void awaitChildFailure(LspOperationObserver observer) throws Exception {
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    while (System.nanoTime() < deadline) {
      observer.requireHealthy();
      Thread.sleep(20);
    }
    throw new AssertionError("descendant lifecycle did not fail");
  }

  @Test
  void refusesChildFailureAfterEntry() throws Exception {
    try (var observer = observe("child-failure", EntryChild.class.getName())) {
      var child = observer.awaitChild();
      child.release();
      IOException failure = assertThrows(IOException.class, child::entries);
      assertTrue(failure.getCause().getMessage().contains("uncaught descendant exception"));
    }
  }

  @Test
  void refusesAChildWithoutItsMainEntry() throws Exception {
    try (var observer = observe("normal", NoMain.class.getName())) {
      assertThrows(IOException.class, observer::awaitChild);
      assertThrows(IOException.class, observer::entries);
    }
  }

  @Test
  void stopsAHeldOwnedChildAndItsCollectors() throws Exception {
    long pid;
    try {
      try (var observer = observe("normal", EntryChild.class.getName())) {
        pid = observer.awaitChild().pid();
        Thread.currentThread().interrupt();
      }
      assertTrue(Thread.currentThread().isInterrupted());
    } finally {
      Thread.interrupted();
    }
    assertTrue(ProcessHandle.of(pid).isEmpty());
    assertTrue(!Files.exists(temporary.resolve("entry-0")));
  }

  static void replacesTheRealPackagedCompileChildCheckpoint(Path temporary) throws Exception {
    Path engine = Path.of(System.getProperty("assembly.engineDir")).toAbsolutePath();
    Path fixture = FixtureRoots.fromEngine(engine).resolve("serve/members");
    Path site = temporary.toRealPath().resolve("site");
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, site);
    FixtureWorld.stage(site);
    var front = LspRuntimeConformance.command(engine, fixture, "serve");
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.set(4, "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild");
    command.add("compile");
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            "org.assemblyengine.cli.ChildLauncher#start",
            "org.assemblyengine.cli.ServeChild",
            List.of(command));
    try (var calls = Executors.newVirtualThreadPerTaskExecutor();
        var observer = new LspOperationObserver(front, site, Duration.ofSeconds(30), descendants)) {
      var transcript = LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site);
      send(observer.process(), WorldTranscript.client(transcript.get(0), site));
      var child = observer.awaitChild();
      assertTrue(ProcessHandle.of(child.pid()).orElseThrow().isAlive());
      child.release();
      var requests = new CheckpointRequests(observer.process(), child, calls);
      requests.compile(transcript.get(1));
      String snapshot =
          LspRuntimeInitialSnapshot.of(
              engine.getParent(), site, new LspRuntimeInitialSnapshot.Selected(false, false));
      var members = new ObjectMapper().readTree(WorldTranscript.client(transcript.get(13), site));
      ((ObjectNode) members.path("params")).put("snapshot", snapshot);
      int generation =
          verifyCheckpointOmissions(
              requests, members.toString(), WorldTranscript.client(transcript.get(23), site));
      verifyEmptyAndRestoredInputs(requests, generation);
      requests.verifyWrongGenerationIsRejected();
    }
  }

  private static int verifyCheckpointOmissions(
      CheckpointRequests requests, String members, String print) throws Exception {
    var omitted =
        requests.replace("omit", new LspOperationObserver.Child.Selection(false, true, true));
    assertFalse(omitted.virtualThread(), "the compile request runs on its platform reader thread");
    assertTrue(omitted.inputs());
    assertEquals(-32801, requests.reply(members, 13).path("error").path("code").asInt());

    var restored =
        requests.replace("restore", new LspOperationObserver.Child.Selection(true, true, true));
    assertTrue(restored.inputs());
    assertEquals(omitted.generation(), restored.generation());
    assertTrue(requests.reply(members, 13).has("result"));

    var noMetadata =
        requests.replace("metadata", new LspOperationObserver.Child.Selection(true, false, true));
    assertEquals(restored.generation(), noMetadata.generation());
    assertEquals(-32801, requests.reply(members, 13).path("error").path("code").asInt());

    var noInputs =
        requests.replace("inputs", new LspOperationObserver.Child.Selection(true, true, false));
    assertEquals(restored.generation(), noInputs.generation());
    assertEquals(-32801, requests.reply(print, 23).path("error").path("code").asInt());
    return restored.generation();
  }

  private static void verifyEmptyAndRestoredInputs(CheckpointRequests requests, int generation)
      throws Exception {
    var empty = requests.replaceWithEmptyInputs("empty");
    assertTrue(empty.inputs());
    assertTrue(empty.emptyInputs());
    assertEquals(generation, empty.generation());

    var actual =
        requests.replace(
            "restore-inputs", new LspOperationObserver.Child.Selection(true, true, true));
    assertTrue(actual.inputs());
    assertFalse(actual.emptyInputs());
    assertEquals(generation, actual.generation());
  }

  /// Drives one request at a time so the held view and the framed reply can be correlated.
  private record CheckpointRequests(
      Process process, LspOperationObserver.Child child, ExecutorService calls) {
    void compile(String compile) throws Exception {
      assertEquals(1, response(process, calls).path("id").asInt());
      send(process, compile);
      for (int index = 0; ; index++) {
        String id = "barrier" + index;
        send(process, request(id));
        var answer = responseWithId(id);
        assertTrue(answer.path("result").has("snapshot"), answer.toString());
        if (!answer.path("result").path("snapshot").isNull()) {
          return;
        }
        assertTrue(index < 100, "compile never completed");
      }
    }

    JsonNode reply(String message, int id) throws Exception {
      send(process, message);
      var reply = response(process, calls);
      assertTrue(reply.path("id").isIntegralNumber(), reply.toString());
      assertEquals(id, reply.path("id").asInt(), reply.toString());
      return reply;
    }

    LspOperationObserver.Child.Checkpoint replace(
        String id, LspOperationObserver.Child.Selection selection) throws Exception {
      armAndSend(id);
      var checkpoint =
          calls.submit(() -> child.replaceCheckpoint(selection)).get(30, TimeUnit.SECONDS);
      responseWithId(id);
      return checkpoint;
    }

    LspOperationObserver.Child.Checkpoint replaceWithEmptyInputs(String id) throws Exception {
      armAndSend(id);
      var checkpoint = calls.submit(child::replaceWithEmptyInputs).get(30, TimeUnit.SECONDS);
      responseWithId(id);
      return checkpoint;
    }

    void verifyWrongGenerationIsRejected() throws Exception {
      armAndSend("wrong-generation");
      var failure =
          assertThrows(
              ExecutionException.class,
              () ->
                  calls
                      .submit(() -> {
                        child.verifyFreshCheckpoint(Integer.MAX_VALUE);
                        return null;
                      })
                      .get(30, TimeUnit.SECONDS));
      assertEquals("cannot verify fresh checkpoint", failure.getCause().getMessage());
      assertEquals(
          "fresh checkpoint generation did not advance",
          failure.getCause().getCause().getMessage());
      assertTrue(ProcessHandle.of(child.pid()).isEmpty());
    }

    private void armAndSend(String id) throws Exception {
      child.holdNextCheckpoint();
      send(process, request(id));
    }

    private JsonNode responseWithId(String id) throws Exception {
      var reply = response(process, calls);
      assertTrue(reply.path("id").isString(), reply.toString());
      assertEquals(id, reply.path("id").asString(), reply.toString());
      return reply;
    }
  }

  private enum Probe {
    REQUEST,
    TIMEOUT
  }

  static void verifyPreCompile(Path temporary, boolean timeout) throws Exception {
    Probe probe = timeout ? Probe.TIMEOUT : Probe.REQUEST;
    Path engine = Path.of(System.getProperty("assembly.engineDir")).toAbsolutePath();
    Path fixture = FixtureRoots.fromEngine(engine).resolve("serve/members");
    Path site = temporary.toRealPath().resolve("site");
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, site);
    FixtureWorld.stage(site);
    var front = LspRuntimeConformance.command(engine, fixture, "serve");
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.set(4, "org.assemblyengine.cli/org.assemblyengine.cli.ServeChild");
    command.add("compile");
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            "org.assemblyengine.cli.ChildLauncher#start",
            "org.assemblyengine.cli.ServeChild",
            List.of(command));
    try (var calls = Executors.newVirtualThreadPerTaskExecutor();
        var observer = new LspOperationObserver(front, site, Duration.ofSeconds(5), descendants)) {
      Process process = observer.process();
      send(
          process,
          WorldTranscript.client(
              LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).getFirst(), site));
      var child = observer.awaitChild();
      child.release();
      assertEquals(1, response(process, calls).path("id").asInt());
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (true) {
        try {
          child.holdNextCheckpoint();
          break;
        } catch (IOException failure) {
          if (!failure.getMessage().contains("workspace class is missing")
              || System.nanoTime() >= deadline) {
            throw failure;
          }
          Thread.sleep(10);
        }
      }
      if (probe == Probe.REQUEST) {
        send(process, request("before-compile"));
      }
      var failure =
          assertThrows(
              ExecutionException.class,
              () ->
                  calls
                      .submit(() ->
                          child.replaceCheckpoint(
                              new LspOperationObserver.Child.Selection(false, true, true)))
                      .get(10, TimeUnit.SECONDS));
      if (probe == Probe.REQUEST) {
        assertTrue(failure.getCause().getMessage().contains("cannot replace checkpoint"));
        assertTrue(
            failure.getCause().getCause().getMessage().contains("checkpoint stage is not ready"));
      } else {
        assertTrue(failure.getCause().getMessage().contains("checkpoint entry timed out"));
      }
      assertTrue(ProcessHandle.of(child.pid()).isEmpty());
    }
  }

  private static String request(String id) {
    return "{\"jsonrpc\":\"2.0\",\"id\":\"" + id + "\",\"method\":\"ae/elements\"}";
  }

  private static void send(Process process, String message) throws IOException {
    byte[] body = message.getBytes(StandardCharsets.UTF_8);
    process
        .getOutputStream()
        .write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    process.getOutputStream().write(body);
    process.getOutputStream().flush();
  }

  private static JsonNode response(Process process, ExecutorService calls) throws Exception {
    String body =
        calls
            .submit(() -> LspRuntimeFrames.read(process.getInputStream()).orElseThrow())
            .get(30, TimeUnit.SECONDS);
    return new ObjectMapper().readTree(body);
  }

  private LspOperationObserver observe(String mode, String main) throws Exception {
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    String classes =
        Path.of(Front.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    var child = List.of(executable, "-cp", classes, main, temporary.resolve("entry-0").toString());
    var descendants =
        new LspOperationObserver.DescendantLaunch(
            Front.class.getName() + "#main", main, List.of(child));
    var front =
        List.of(
            executable,
            "-cp",
            classes,
            Front.class.getName(),
            temporary.toString(),
            "1",
            main,
            mode);
    return new LspOperationObserver(front, temporary, TIMEOUT, descendants);
  }

  /// Uses the same mutable command list and public start seam as the packaged launcher.
  public static final class Front {
    private Front() {}

    public static void main(String[] args) throws Exception {
      String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
      String classes = System.getProperty("java.class.path");
      var pending = new ArrayList<Process>();
      for (int index = 0; index < Integer.parseInt(args[1]); index++) {
        var command =
            new ArrayList<>(
                List.of(
                    executable,
                    "-cp",
                    classes,
                    args[2],
                    Path.of(args[0], "entry-" + index).toString()));
        if (args[3].equals("wrong-shape")) {
          command.add("unexpected");
        }
        var builder = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT);
        if (args[3].equals("missing-attach")) {
          builder.environment().put("JAVA_TOOL_OPTIONS", "-XX:AssemblyObserverMissingAttachment");
        }
        if (args[3].equals("child-failure")) {
          builder.environment().put("ASSEMBLY_OBSERVER_CHILD_FAILURE", "true");
        }
        Process child = builder.start();
        pending.add(child);
        System.out.println(child.pid());
        System.out.flush();
        if (args[3].equals("prepare-race") || args[3].equals("effect-race")) {
          System.in.read();
          int childSignal = args[3].equals("effect-race") ? 2 : 1;
          child.getOutputStream().write(childSignal);
          child.getOutputStream().flush();
          System.in.read();
          raceRealChild(child, false);
          return;
        }
        if (args[3].equals("shutdown-daemon")) {
          System.in.read();
          raceDaemonChild(child, Path.of(args[0]));
          return;
        }
        if (args[3].startsWith("shutdown-race")) {
          System.in.read();
          raceRealChild(child, args[3].equals("shutdown-race-unrelated"));
          return;
        }
        if (args[3].equals("parent-kill")) {
          System.in.read();
          child.destroyForcibly();
        }
        if (pending.size() == 2 || index == Integer.parseInt(args[1]) - 1) {
          finishChildren(pending, args[3]);
        }
      }
    }

    private static void finishChildren(List<Process> pending, String mode) throws Exception {
      if (mode.equals("manual-stops")) {
        stopInReverseOrder(pending);
      } else {
        for (Process waiting : pending) {
          if (waiting.waitFor() != 0) {
            throw new IOException("child failed");
          }
        }
      }
      pending.clear();
    }

    private static void stopInReverseOrder(List<Process> pending) throws Exception {
      Class<?> type = Class.forName("org.assemblyengine.serve.Child");
      var constructor = type.getDeclaredConstructor(Process.class);
      constructor.setAccessible(true);
      var end = type.getDeclaredMethod("end");
      end.setAccessible(true);
      for (Process child : pending.reversed()) {
        if (System.in.read() < 0) {
          throw new IOException("missing stop signal");
        }
        end.invoke(constructor.newInstance(child));
        child.waitFor();
      }
    }

    private static void raceDaemonChild(Process process, Path directory) throws Exception {
      Runtime.getRuntime()
          .addShutdownHook(
              new Thread(() -> {
                try {
                  Files.writeString(directory.resolve("shutdown"), "started");
                  process.waitFor();
                } catch (IOException | InterruptedException failure) {
                  throw new IllegalStateException(failure);
                }
              }));
      Class<?> type = Class.forName("org.assemblyengine.serve.Child");
      var constructor = type.getDeclaredConstructor(Process.class);
      constructor.setAccessible(true);
      Object child = constructor.newInstance(process);
      Class<?> listener = Class.forName("org.assemblyengine.serve.Child$Listener");
      var failure = type.getDeclaredMethod("end", listener);
      failure.setAccessible(true);
      Object callback =
          java.lang.reflect.Proxy.newProxyInstance(
              listener.getClassLoader(),
              new Class<?>[] {listener},
              (proxy, method, arguments) -> null);
      var feeder = type.getDeclaredField("feeder");
      feeder.setAccessible(true);
      feeder.set(
          child,
          new CoordinatedFeeder(
              () -> {
                try {
                  failure.invoke(child, callback);
                } catch (ReflectiveOperationException problem) {
                  throw new RuntimeException(problem);
                }
              },
              true));
      var end = type.getDeclaredMethod("end");
      end.setAccessible(true);
      try {
        end.invoke(child);
      } catch (java.lang.reflect.InvocationTargetException expected) {
        if (!(expected.getCause() instanceof DaemonExit)) {
          throw expected;
        }
      }
    }

    private static final class DaemonExit extends RuntimeException {}

    private static void raceRealChild(Process process, boolean unrelated) throws Exception {
      Class<?> type = Class.forName("org.assemblyengine.serve.Child");
      var constructor = type.getDeclaredConstructor(Process.class);
      constructor.setAccessible(true);
      Object child = constructor.newInstance(process);
      Class<?> listener = Class.forName("org.assemblyengine.serve.Child$Listener");
      var failure = type.getDeclaredMethod("end", listener);
      failure.setAccessible(true);
      Object callback =
          java.lang.reflect.Proxy.newProxyInstance(
              listener.getClassLoader(),
              new Class<?>[] {listener},
              (proxy, method, arguments) -> null);

      var feeder = type.getDeclaredField("feeder");
      feeder.setAccessible(true);
      feeder.set(
          child,
          new CoordinatedFeeder(() -> {
            try {
              failure.invoke(child, callback);
              if (unrelated) {
                process.destroyForcibly();
              }
            } catch (ReflectiveOperationException problem) {
              throw new RuntimeException(problem);
            }
          }));

      var end = type.getDeclaredMethod("end");
      end.setAccessible(true);
      end.invoke(child);
    }

    private static final class CoordinatedFeeder
        extends java.util.concurrent.AbstractExecutorService {
      private final Runnable failure;
      private final boolean daemon;

      private CoordinatedFeeder(Runnable failure) {
        this(failure, false);
      }

      private CoordinatedFeeder(Runnable failure, boolean daemon) {
        this.failure = failure;
        this.daemon = daemon;
      }

      @Override
      public List<Runnable> shutdownNow() {
        try {
          Thread thread = Thread.ofPlatform().daemon(daemon).unstarted(failure);
          var failed = new java.util.concurrent.atomic.AtomicReference<Throwable>();
          thread.setUncaughtExceptionHandler((_, problem) -> failed.set(problem));
          thread.start();
          if (daemon) {
            System.in.read();
            throw new DaemonExit();
          }
          thread.join();
          if (failed.get() != null) {
            throw new IllegalStateException(failed.get());
          }
        } catch (IOException failure) {
          throw new IllegalStateException(failure);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(interrupted);
        }
        return List.of();
      }

      @Override
      public void shutdown() {
        throw new UnsupportedOperationException();
      }

      @Override
      public boolean isShutdown() {
        return false;
      }

      @Override
      public boolean isTerminated() {
        return false;
      }

      @Override
      public boolean awaitTermination(long timeout, TimeUnit unit) {
        return false;
      }

      @Override
      public void execute(Runnable task) {
        throw new UnsupportedOperationException();
      }
    }
  }

  /// Its first Java entry action leaves a witness checked around the debugger barrier.
  public static final class EntryChild {
    private EntryChild() {}

    public static void main(String[] args) throws IOException {
      if (System.getenv("ASSEMBLY_OBSERVER_CHILD_FAILURE") != null) {
        throw new IOException("deliberate probe failure");
      }
      Files.writeString(Path.of(args[0]), "entered", StandardCharsets.UTF_8);
    }
  }

  /// A real Java launch that cannot reach the required entry point.
  public static final class NoMain {
    private NoMain() {}
  }

  /// Waits for input until the test terminates the target VM.
  public static final class WaitingTarget {
    private WaitingTarget() {}

    public static void main(String[] args) throws IOException {
      if (args.length > 0) {
        Files.writeString(Path.of(args[0]), "entered", StandardCharsets.UTF_8);
      }
      System.in.read();
    }
  }

  /// Waits for a control signal before preparing a class or attempting a forbidden write.
  public static final class LateTarget {
    /// Executes only the selected late observation after its launch has been correlated.
    public static void main(String[] args) throws Exception {
      if (System.in.read() == 2) {
        try (var output =
            new FileOutputStream(Path.of(args[0]).resolveSibling("forbidden").toFile())) {
          int forbiddenContent = 1;
          output.write(forbiddenContent);
        }
        return;
      }
      LatePrepared.run();
      System.in.read();
    }
  }

  /// Supplies a late class-prepare event independently of the child's main entry.
  public static final class LatePrepared {
    static void run() {}
  }
}
