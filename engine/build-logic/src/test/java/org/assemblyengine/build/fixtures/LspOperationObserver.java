package org.assemblyengine.build.fixtures;

import com.sun.jdi.ArrayReference;
import com.sun.jdi.ArrayType;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.ClassType;
import com.sun.jdi.Field;
import com.sun.jdi.IncompatibleThreadStateException;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.InterfaceType;
import com.sun.jdi.Location;
import com.sun.jdi.LongValue;
import com.sun.jdi.Method;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VMDisconnectedException;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.Value;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.connect.ListeningConnector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.ClassPrepareEvent;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.event.ExceptionEvent;
import com.sun.jdi.event.MethodExitEvent;
import com.sun.jdi.event.VMDeathEvent;
import com.sun.jdi.event.VMDisconnectEvent;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/// Observes operation entries in a suspended packaged Java process.
final class LspOperationObserver implements AutoCloseable {
  static final Set<String> TARGETS = Set.of(
      "org.assemblyengine.engine.Engine#apply",
      "org.assemblyengine.engine.Engine#rollBack",
      "org.assemblyengine.engine.Engine#rollBackStages",
      "org.assemblyengine.engine.Engine#check",
      "org.assemblyengine.engine.apply.Applier#apply",
      "org.assemblyengine.engine.apply.Rollbacker#rollBack",
      "org.assemblyengine.engine.apply.Rollbacker#rollBackStages",
      "org.assemblyengine.engine.apply.Verifier#verify",
      "org.assemblyengine.engine.store.SyncClient#send");

  private static final long STOP_EXIT_LIMIT_MILLIS = TimeUnit.SECONDS.toMillis(10);
  private static final long QUIESCE_POLL_MILLIS = 20;

  private final VirtualMachine vm;
  private final Process process;
  private final ExecutorService events = Executors.newSingleThreadExecutor();
  private final Set<ReferenceType> prepared = new HashSet<>();
  private final Future<List<String>> entries;
  private final Duration timeout;
  private final DescendantLaunch descendants;
  private final SessionEffects effects;
  private final boolean automaticChildren;
  private final boolean holdCompileChild;
  private final Runnable stopEventHook;
  private final PrepareProbe prepareProbe;
  private final boolean requireEventSink;
  private boolean childStopArmed;
  private boolean eventTargetPrepared;
  private final ExecutorService childEvents = Executors.newCachedThreadPool();
  private final List<Child> children = new CopyOnWriteArrayList<>();
  private final BlockingQueue<Child> launchedChildren = new LinkedBlockingQueue<>();
  private boolean closing;
  private final CompletableFuture<Method> editorCompile = new CompletableFuture<>();
  private final CompletableFuture<HeldCompile> heldCompile = new CompletableFuture<>();
  private final CompletableFuture<Void> compileExited = new CompletableFuture<>();
  private final CompletableFuture<Void> workerExited = new CompletableFuture<>();
  private final List<CancellationInterrupt> cancellationInterrupts = new CopyOnWriteArrayList<>();
  private BreakpointRequest cancellations;

  /// A real compiler invocation stopped after computing its return value.
  private record HeldCompile(EventSet batch, ThreadReference thread) {}

  /// An interrupt that a task's cancellation issued: the thread it targets and the cancelled task.
  private record CancellationInterrupt(ObjectReference thread, ObjectReference task) {}

  /// Coordinates a prepared class or an already delivered effect before child inspection.
  record PrepareProbe(String type, Consumer<VirtualMachine> hook, Runnable effectHook) {}

  /// Chooses child observation and the controls that suspend its real debugger events.
  record ObservationControls(boolean observeEffects, boolean automaticChildren, boolean holdCompileChild,
      Runnable stopEventHook, PrepareProbe prepareProbe) {}

  /// Pins the caller and complete permitted commands, including the selected child inputs.
  record DescendantLaunch(String caller, String main, List<List<String>> commands, int expectedExit) {
    DescendantLaunch(String caller, String main, List<List<String>> commands) {
      this(caller, main, commands, 0);
    }

    DescendantLaunch {
      commands = commands.stream().map(List::copyOf).toList();
      if (commands.isEmpty()) {
        throw new IllegalArgumentException("descendant commands are empty");
      }
      for (var command : commands) {
        boolean classPath = command.size() >= 4 && command.get(1).equals("-cp")
            && command.get(3).equals(main);
        boolean modulePath = command.size() >= 5 && command.get(1).equals("--module-path")
            && command.get(3).equals("--module") && command.get(4).endsWith("/" + main);
        boolean workerPath = command.size() == 9 && command.get(1).equals("--add-modules")
            && command.get(2).equals("ALL-DEFAULT")
            && command.get(3).equals("--enable-native-access=org.assemblyengine.cli")
            && command.get(4).equals("--module-path") && command.get(6).equals("--module")
            && command.get(7).endsWith("/" + main) && command.get(8).equals("worker");
        if (!classPath && !modulePath && !workerPath) {
          throw new IllegalArgumentException("unsupported descendant Java main command");
        }
      }
    }
  }

  /// Starts the target suspended, installs all requests and only then resumes it.
  LspOperationObserver(List<String> command, Path directory, Duration timeout) throws IOException {
    this(command, directory, timeout, null);
  }

  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants) throws IOException {
    this(command, directory, timeout, descendants, false);
  }

  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants, boolean observeEffects) throws IOException {
    this(command, directory, timeout, descendants, observeEffects, false);
  }

  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants, boolean observeEffects, boolean automaticChildren) throws IOException {
    this(command, directory, timeout, descendants, observeEffects, automaticChildren, false);
  }

  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants, boolean observeEffects, boolean automaticChildren, boolean holdCompileChild)
      throws IOException {
    this(command, directory, timeout, descendants, observeEffects, automaticChildren, holdCompileChild, () -> {});
  }

  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants, boolean observeEffects, boolean automaticChildren, boolean holdCompileChild,
      Runnable stopEventHook) throws IOException {
    PrepareProbe prepareProbe = null;
    this(command, directory, timeout, descendants,
        new ObservationControls(observeEffects, automaticChildren, holdCompileChild, stopEventHook, prepareProbe));
  }

  /// Arms the selected event controls before the front or its descendants can execute.
  LspOperationObserver(List<String> command, Path directory, Duration timeout,
      DescendantLaunch descendants, ObservationControls controls) throws IOException {
    boolean observeEffects = controls.observeEffects();
    this.timeout = timeout;
    this.descendants = descendants;
    effects = observeEffects ? new SessionEffects(directory) : null;
    automaticChildren = controls.automaticChildren();
    holdCompileChild = controls.holdCompileChild();
    stopEventHook = controls.stopEventHook();
    prepareProbe = controls.prepareProbe();

    requireEventSink = observeEffects && (command.size() > 3 && command.get(1).equals("-cp")
        && command.get(3).equals("org.assemblyengine.cli.Main")
        || command.size() > 4 && command.get(1).equals("--module-path")
        && command.get(4).endsWith("/org.assemblyengine.cli.Main"));
    if (observeEffects) {
      SessionEffects.requireRuntime(command);
    }
    var launched = launch(command, directory, timeout);
    vm = launched.vm();
    process = launched.process();

    try {
      List<String> types = TARGETS.stream()
          .map(target -> target.substring(0, target.indexOf('#'))).distinct().toList();
      if (descendants != null) {
        types = new ArrayList<>(types);
        types.add("java.lang.ProcessBuilder");
        types.add("org.assemblyengine.serve.Child");
      }
      if (effects != null) {
        types = new ArrayList<>(types);
        types.addAll(SessionEffects.targetClasses());
      }
      for (String type : types) {
        var request = vm.eventRequestManager().createClassPrepareRequest();
        request.addClassFilter(type);
        request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        request.enable();
      }

      for (ReferenceType type : vm.allClasses()) {
        boolean targeted = TARGETS.stream().anyMatch(target -> target.startsWith(type.name() + "#"));
        targeted |= effects != null && SessionEffects.targetClasses().contains(type.name());
        if (type.isPrepared() && (targeted
            || descendants != null && (type.name().equals("java.lang.ProcessBuilder")
                || type.name().equals("org.assemblyengine.serve.Child")))) {
          arm(type);
        }
      }
      entries = events.submit(() -> {
        try {
          return collect();
        } catch (Exception failure) {
          editorCompile.completeExceptionally(failure);
          heldCompile.completeExceptionally(failure);
          compileExited.completeExceptionally(failure);
          workerExited.completeExceptionally(failure);
          throw failure;
        }
      });
    } catch (Exception failure) {
      process.destroyForcibly();
      try {
        try {
          vm.dispose();
        } catch (VMDisconnectedException _) {
          // The target has already terminated.
        } catch (RuntimeException cleanup) {
          failure.addSuppressed(cleanup);
        }
        if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
          failure.addSuppressed(new IOException("observed process could not be stopped"));
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        failure.addSuppressed(interrupted);
      } finally {
        events.shutdownNow();
      }
      throw new IOException("cannot arm operation observer", failure);
    }
  }

  Process process() {
    return process;
  }

  Child awaitChild() throws IOException, InterruptedException {
    Child child = launchedChildren.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
    if (child == null) {
      requireHealthy();
      throw new IOException("descendant launch timed out");
    }
    child.awaitEntry();
    return child;
  }

  void requireHealthy() throws IOException, InterruptedException {
    for (Child child : children) {
      if (child.result.isCompletedExceptionally()) {
        await(child.result, "descendant lifecycle");
      }
    }
    if (entries.isDone()) {
      entries();
    }
  }

  /// Holds exactly the next real compiler return while other workers remain runnable.
  void holdNextCompile() throws IOException, InterruptedException {
    Method method = await(editorCompile, "editor compiler preparation");
    byte[] code = method.bytecodes();
    int returnIndex = editorCompileReturnIndex(code);

    holdNextEntryAt(method.locationOfCodeIndex(returnIndex));
  }

  /// Holds the next thread to reach the first line of a loaded class's method, as a held compile.
  void holdNextEntryTo(String type, String method) throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    var classes = vm.classesByName(type);
    while (classes.stream().noneMatch(ReferenceType::isPrepared) && System.nanoTime() < deadline) {
      Thread.sleep(QUIESCE_POLL_MILLIS);
      classes = vm.classesByName(type);
    }
    var methods = classes.size() == 1 ? classes.getFirst().methodsByName(method) : List.<Method>of();
    if (methods.size() != 1) {
      throw new IllegalArgumentException("method is not loaded or is ambiguous: " + type + "#" + method);
    }
    holdNextEntryAt(methods.getFirst().location());
  }

  private void holdNextEntryAt(Location location) throws IOException {
    observeCancellationInterrupts();

    var request = vm.eventRequestManager().createBreakpointRequest(location);
    request.putProperty("compile-return", Boolean.TRUE);
    request.addCountFilter(1);
    request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
    request.enable();
  }

  /// Stops every caller of `Thread.interrupt` so the collector can record which task's cancellation
  /// interrupted which thread before the caller goes on.
  private void observeCancellationInterrupts() throws IOException {
    if (cancellations != null) {
      return;
    }
    var types = vm.classesByName("java.lang.Thread");
    var methods = types.size() == 1 ? types.getFirst().methodsByName("interrupt", "()V") : List.<Method>of();
    if (methods.size() != 1) {
      throw new IOException("thread interrupt method is missing or ambiguous");
    }

    var request = vm.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
    request.putProperty("cancellation-interrupt", Boolean.TRUE);
    request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
    request.enable();
    cancellations = request;
  }

  /// Removes the stop at `Thread.interrupt`, so the target can exit with no caller held there.
  ///
  /// A caller's stack is readable only while its event keeps it suspended, and the debugger agent
  /// releases every thread it suspended when the target begins to exit, before it reports the
  /// target's death. A caller stopped by an interrupt made during the exit, such as an executor
  /// waking its idle workers to end them, would lose its suspension while the collector reads it.
  /// JDI drops an event of a deleted request and resumes its thread itself, so once this returns
  /// the collector takes no further caller from its queue.
  private void endCancellationObservation() {
    if (cancellations != null) {
      vm.eventRequestManager().deleteEventRequest(cancellations);
      cancellations = null;
    }
  }

  /// Records the call when the interrupting frame's caller is a task cancellation.
  private void recordCancellationInterrupt(ThreadReference caller) throws IncompatibleThreadStateException {
    if (caller.frameCount() < 2) {
      return;
    }
    var interrupt = caller.frame(0);
    var cancel = caller.frame(1);
    var method = cancel.location().method();
    if (method.declaringType().name().equals("java.util.concurrent.FutureTask")
        && method.name().equals("cancel")) {
      cancellationInterrupts.add(new CancellationInterrupt(interrupt.thisObject(), cancel.thisObject()));
    }
  }

  static int editorCompileReturnIndex(byte[] code) throws IOException {
    // This facade has one straight-line invocation, of the planner's editor compile with the
    // selected inputs and the buffers, and one object return. The planner is made with the
    // engine's component session and snapshot cache, so a cached snapshot load happens inside that
    // compile and the return is still that of a real compile. Constant-pool indexes may vary, but
    // a different instruction shape requires a deliberate update.
    int[] shape = {0xbb, -1, -1, 0x59, 0x2a, 0xb4, -1, -1, 0xb8, -1, -1,
        0x2a, 0xb4, -1, -1, 0x2a, 0xb4, -1, -1, 0xb7, -1, -1, 0x2b, 0x2c, 0xb6, -1, -1, 0xb0};
    if (code.length != shape.length) {
      throw new IOException("unsupported editor compiler bytecode length: " + code.length);
    }
    for (int index = 0; index < shape.length; index++) {
      if (shape[index] >= 0 && Byte.toUnsignedInt(code[index]) != shape[index]) {
        throw new IOException("unsupported editor compiler instruction at " + index);
      }
    }

    return code.length - 1;
  }

  ThreadReference awaitHeldCompile() throws IOException, InterruptedException {
    return await(heldCompile, "editor compiler return").thread();
  }

  /// Requires the cancellation of the held worker's task to have interrupted that worker, and on
  /// failure names every thread of its VM. Only reads the target's state, so the held thread stays
  /// suspended.
  ///
  /// The evidence is the cancelling call, recorded before the canceller went on. The worker's own
  /// flag is no evidence: an interrupt that reaches a thread still waiting inside the debugger
  /// agent's report of its breakpoint is cleared from the flag and held by the agent, which sets
  /// it again only when the thread resumes.
  ///
  /// The check ends the observation of interrupts, since nothing reads a later one. The caller runs
  /// it after the answer that follows the cancellation, so that cancellation is already recorded.
  void requireHeldCompileInterrupted() throws IOException, InterruptedException {
    ThreadReference held = await(heldCompile, "editor compiler return").thread();
    endCancellationObservation();

    ObjectReference task = runningTask(held);
    boolean interrupted = cancellationInterrupts.stream()
        .anyMatch(interrupt -> interrupt.thread().equals(held) && interrupt.task().equals(task));
    if (!interrupted) {
      throw new IOException("held editor compiler worker was not interrupted\n" + threadDump(held, task));
    }
  }

  /// Finds the task whose run the held thread is in.
  private static ObjectReference runningTask(ThreadReference thread) throws IOException {
    try {
      for (var frame : thread.frames()) {
        var method = frame.location().method();
        if (method.declaringType().name().equals("java.util.concurrent.FutureTask")
            && method.name().equals("run")) {
          return frame.thisObject();
        }
      }
      throw new IOException("held editor compiler worker runs no task\n" + compileDescription(thread));
    } catch (IncompatibleThreadStateException failure) {
      throw new IOException("held editor compiler worker frames are unreadable", failure);
    }
  }

  /// Names the held thread, the compile it runs, the interrupts cancellations issued and each
  /// thread by name then debugger id.
  private String threadDump(ThreadReference held, ObjectReference task) {
    var dump = new StringBuilder();
    dump.append("held thread: ").append(threadLabel(held)).append('\n');
    dump.append("held compile: ").append(compileDescription(held)).append('\n');
    dump.append("held task: ").append(taskDescription(held)).append('\n');
    dump.append("cancellation interrupts: ").append(cancellationDescription(held, task)).append('\n');
    dump.append("threads of the observed VM (name, tid, debuggerId, state, interrupted):");
    List<ThreadReference> threads;
    try {
      threads = new ArrayList<>(held.virtualMachine().allThreads());
    } catch (RuntimeException failure) {
      return dump.append("\n  unreadable: ").append(failure).toString();
    }

    // Each label is read once, so a thread that dies or is renamed mid-sort cannot make the order
    // inconsistent, and the printed name is the one sorted on.
    var lines = new ArrayList<ThreadLine>();
    for (ThreadReference thread : threads) {
      lines.add(new ThreadLine(threadName(thread), thread.uniqueID(), threadLabel(thread)));
    }
    lines.sort(Comparator.comparing(ThreadLine::name).thenComparingLong(ThreadLine::debuggerId));
    for (ThreadLine line : lines) {
      dump.append("\n  ").append(line.label());
    }
    return dump.toString();
  }

  /// One thread's sort keys and its printed label.
  private record ThreadLine(String name, long debuggerId, String label) {}

  /// Lists each recorded cancellation interrupt by its target and whether it cancelled the held task.
  private String cancellationDescription(ThreadReference held, ObjectReference task) {
    var text = new ArrayList<String>();
    for (CancellationInterrupt interrupt : cancellationInterrupts) {
      String target = interrupt.thread().equals(held) ? "the held worker"
          : interrupt.thread() instanceof ThreadReference other ? threadName(other) : "an unknown thread";
      String cancelled = interrupt.task().equals(task) ? "the held task" : "another task";
      text.add(target + " by cancelling " + cancelled);
    }
    return text.isEmpty() ? "none" : String.join("; ", text);
  }

  private static String threadLabel(ThreadReference thread) {
    return threadName(thread) + ", tid=" + threadId(thread) + ", debuggerId=" + thread.uniqueID()
        + ", state=" + threadState(thread) + ", interrupted=" + interruptedFlag(thread);
  }

  /// Reads the thread's own id field, which is the id logs and `jstack` show.
  private static String threadId(ThreadReference thread) {
    try {
      var field = fieldNamed(thread.referenceType(), "tid");
      if (field == null || !(thread.getValue(field) instanceof LongValue value)) {
        return "unreadable";
      }
      return Long.toString(value.value());
    } catch (RuntimeException _) {
      return "unreadable";
    }
  }

  /// Finds a field declared by the type or any superclass, private ones included.
  private static Field fieldNamed(ReferenceType type, String name) {
    for (ReferenceType current = type; current != null;
        current = current instanceof ClassType classType ? classType.superclass() : null) {
      for (Field declared : current.fields()) {
        if (declared.name().equals(name)) {
          return declared;
        }
      }
    }
    return null;
  }

  private static String threadName(ThreadReference thread) {
    try {
      return thread.name();
    } catch (RuntimeException _) {
      return "<unreadable name>";
    }
  }

  private static String threadState(ThreadReference thread) {
    try {
      return switch (thread.status()) {
        case ThreadReference.THREAD_STATUS_ZOMBIE -> "ZOMBIE";
        case ThreadReference.THREAD_STATUS_RUNNING -> "RUNNING";
        case ThreadReference.THREAD_STATUS_SLEEPING -> "SLEEPING";
        case ThreadReference.THREAD_STATUS_MONITOR -> "MONITOR";
        case ThreadReference.THREAD_STATUS_WAIT -> "WAIT";
        case ThreadReference.THREAD_STATUS_NOT_STARTED -> "NOT_STARTED";
        default -> "UNKNOWN";
      } + (thread.isSuspended() ? " (suspended)" : "");
    } catch (RuntimeException _) {
      return "unreadable";
    }
  }

  /// Reads the thread's own flag field, as the VM holds it, without running any code in the target.
  private static String interruptedFlag(ThreadReference thread) {
    try {
      var field = fieldNamed(thread.referenceType(), "interrupted");
      if (field == null || !(thread.getValue(field) instanceof BooleanValue value)) {
        return "unreadable";
      }
      return Boolean.toString(value.value());
    } catch (RuntimeException _) {
      return "unreadable";
    }
  }

  /// Gives the innermost frames of the suspended held thread, which show the compile it runs.
  private static String compileDescription(ThreadReference held) {
    try {
      var frames = held.frames(0, Math.min(held.frameCount(), 6));
      var text = new ArrayList<String>();
      for (var frame : frames) {
        var location = frame.location();
        text.add(location.declaringType().name() + "#" + location.method().name() + ":" + location.lineNumber());
      }
      return String.join(" <- ", text);
    } catch (IncompatibleThreadStateException | RuntimeException _) {
      return "unknown (frames unreadable)";
    }
  }

  /// Names the scheduler task the held thread runs: its generation against the scheduler's current
  /// one, and its FutureTask state, which shows whether a cancellation reached it. Only reads
  /// fields, so no code runs in the target.
  private static String taskDescription(ThreadReference held) {
    try {
      for (var frame : held.frames()) {
        ObjectReference task = frame.thisObject();
        if (task == null || !task.referenceType().name().endsWith("CompileScheduler$CompileTask")) {
          continue;
        }
        String generation = longField(task, "generation");
        String current = "unreadable";
        var owner = fieldNamed(task.referenceType(), "this$0");
        if (owner != null && task.getValue(owner) instanceof ObjectReference scheduler) {
          current = longField(scheduler, "generation");
        }
        return "generation=" + generation + ", scheduler generation=" + current
            + ", state=" + futureTaskState(task);
      }
      return "no scheduler task in the frames";
    } catch (IncompatibleThreadStateException | RuntimeException _) {
      return "unknown (frames unreadable)";
    }
  }

  private static String longField(ObjectReference object, String name) {
    var field = fieldNamed(object.referenceType(), name);
    if (field == null || !(object.getValue(field) instanceof LongValue value)) {
      return "unreadable";
    }
    return Long.toString(value.value());
  }

  private static String futureTaskState(ObjectReference task) {
    var field = fieldNamed(task.referenceType(), "state");
    if (field == null || !(task.getValue(field) instanceof IntegerValue value)) {
      return "unreadable";
    }
    return switch (value.value()) {
      case 0 -> "NEW";
      case 1 -> "COMPLETING";
      case 2 -> "NORMAL";
      case 3 -> "EXCEPTIONAL";
      case 4 -> "CANCELLED";
      case 5 -> "INTERRUPTING";
      case 6 -> "INTERRUPTED";
      default -> Integer.toString(value.value());
    };
  }

  /// Lists the threads of the observed VM, for tests that compare them with a dump.
  List<ThreadReference> observedThreads() {
    return vm.allThreads();
  }

  /// Observes a normal method exit, rather than FutureTask's synchronous cancellation callback.
  void releaseCompileAndAwaitExit() throws IOException, InterruptedException {
    HeldCompile held = await(heldCompile, "editor compiler return");
    var request = vm.eventRequestManager().createMethodExitRequest();
    request.addClassFilter("org.assemblyengine.engine.Engine");
    request.addThreadFilter(held.thread());
    request.addCountFilter(1);
    request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
    request.enable();

    // Cancellation invokes done on the input thread. Only this worker's run exit
    // proves the supplier and any attempted publication have actually finished.
    var worker = vm.eventRequestManager().createMethodExitRequest();
    worker.addClassFilter("java.util.concurrent.FutureTask");
    worker.addThreadFilter(held.thread());
    worker.putProperty("compile-worker", Boolean.TRUE);
    worker.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
    worker.enable();

    held.batch().resume();
    await(compileExited, "normal editor compiler exit");
    await(workerExited, "normal cancelled worker exit");
  }

  /// Bounds each control barrier and forwards failures from the sole event collector.
  private <T> T await(CompletableFuture<T> barrier, String description)
      throws IOException, InterruptedException {
    try {
      return barrier.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException failure) {
      if (entries.isDone()) {
        try {
          entries.get();
        } catch (ExecutionException collectorFailure) {
          throw new IOException(description + " failed", collectorFailure.getCause());
        }
      }
      throw new IOException(description + " timed out", failure);
    } catch (ExecutionException failure) {
      throw new IOException(description + " failed", failure.getCause());
    }
  }

  /// Connects a suspended child through a bounded loopback listener.
  private static Launched launch(List<String> command, Path directory, Duration timeout)
      throws IOException {
    var connector = listener();
    var arguments = connector.defaultArguments();
    arguments.get("localAddress").setValue("127.0.0.1");
    arguments.get("timeout").setValue(Long.toString(timeout.toMillis()));
    Process child = null;
    VirtualMachine target = null;
    boolean listening = false;

    try {
      String address = connector.startListening(arguments);
      listening = true;
      var debugCommand = new ArrayList<>(command);
      debugCommand.add(1, "-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,"
          + "includevirtualthreads=y,address=" + address);
      child = new ProcessBuilder(debugCommand).directory(directory.toFile()).start();

      target = connector.accept(arguments);
      connector.stopListening(arguments);
      listening = false;
      return new Launched(target, child);
    } catch (Exception failure) {
      if (child != null) {
        child.destroyForcibly();
        try {
          if (!child.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            failure.addSuppressed(new IOException("observed process could not be stopped"));
          }
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          failure.addSuppressed(interrupted);
        }
      }
      if (target != null) {
        try {
          target.dispose();
        } catch (VMDisconnectedException _) {
          // The target has already terminated.
        } catch (RuntimeException cleanup) {
          failure.addSuppressed(cleanup);
        }
      }
      if (listening) {
        try {
          connector.stopListening(arguments);
        } catch (Exception cleanup) {
          failure.addSuppressed(cleanup);
        }
      }
      throw new IOException("cannot connect operation observer", failure);
    }
  }

  /// Holds the process and its connected debugger.
  private record Launched(VirtualMachine vm, Process process) {}

  /// Each listener needs its own connector because the JDK connector's registry is unsynchronized.
  private static ListeningConnector listener() throws IOException {
    for (Connector connector : ServiceLoader.load(Connector.class)) {
      if (connector instanceof ListeningConnector listening
          && connector.name().equals("com.sun.jdi.SocketListen")) {
        return listening;
      }
    }
    throw new IOException("JDI socket listener is unavailable");
  }

  /// Waits for the terminal VM event so queued entries cannot escape an assertion.
  List<String> entries() throws IOException, InterruptedException {
    try {
      var observed = new ArrayList<>(entries.get(timeout.toMillis(), TimeUnit.MILLISECONDS));
      for (Child child : children) {
        observed.addAll(await(child.result, "descendant lifecycle"));
      }
      return List.copyOf(observed);
    } catch (TimeoutException failure) {
      throw new IOException("operation observer did not finish", failure);
    } catch (ExecutionException failure) {
      throw new IOException("operation observer failed", failure.getCause());
    }
  }

  private Child stoppedChild(ObjectReference stopped) throws IOException {
    var matches = children.stream().filter(child -> stopped.equals(child.returnedProcess.getNow(null))).toList();
    if (matches.size() != 1) {
      throw new IOException("unexpected descendant termination process");
    }
    Child child = matches.getFirst();
    var field = stopped.referenceType().fieldByName("pid");
    if (field == null || !(stopped.getValue(field) instanceof IntegerValue pid)
        || child.pid.getNow(-1L) != pid.value()) {
      throw new IOException("unexpected descendant termination process");
    }
    return child;
  }

  private void requireAuthorizedStop(BreakpointEvent entry, Child child, ObjectReference stopped)
      throws Exception {
    var frame = entry.thread().frame(1);
    var caller = frame.location().method();
    if (!stopped.equals(child.returnedProcess.getNow(null)) || stoppedChild(stopped) != child
        || !child.stopIntent || !Objects.equals(frame.thisObject(), child.stopOwner)
        || !caller.declaringType().name().equals("org.assemblyengine.serve.Child")
        || !caller.name().equals("end")
        || !(caller.signature().equals("()V")
            || caller.signature().equals("(Lorg/assemblyengine/serve/Child$Listener;)V"))) {
      throw new IOException("unexpected descendant termination caller or process: " + caller);
    }
    if (!child.expectedStop.get()) {
      // A fast front can exit before its child reaches the debugger, especially under load.
      if (child.automaticRelease) {
        await(child.mainEntry, "descendant main entry before front stop");
      }
      ProcessHandle handle = child.processHandle.getNow(null);
      if (handle == null || !handle.isAlive() || child.stoppedProcessExited() || child.result.isDone()) {
        throw new IOException("unexpected descendant termination process");
      }
    }
    child.expectedStop.set(true);
    child.quiesce();
  }

  /// Records target methods on every thread until an orderly VM termination.
  private List<String> collect() throws Exception {
    var observed = new ArrayList<String>();
    boolean died = false;
    try {
      while (true) {
        var batch = vm.eventQueue().remove();
        boolean held = false;
        boolean exited = false;
        boolean workerFinished = false;
        for (var event : batch) {
          if (event instanceof ClassPrepareEvent prepared) {
            arm(prepared.referenceType());
          } else if (event instanceof BreakpointEvent entry) {
            if (Boolean.TRUE.equals(entry.request().getProperty("session-effect"))) {
              String effect = effects.observe(entry, process.pid());
              if (effect != null) {
                observed.add("front: " + effect);
              }
            }
            if (Boolean.TRUE.equals(entry.request().getProperty("child-launch"))) {
              interceptLaunch(entry);
            }
            if (Boolean.TRUE.equals(entry.request().getProperty("child-stop-intent"))) {
              ObjectReference owner = entry.thread().frame(0).thisObject();
              var field = owner.referenceType().fieldByName("process");
              if (field == null || !(owner.getValue(field) instanceof ObjectReference stopped)) {
                throw new IOException("unexpected descendant termination process");
              }
              Child child = stoppedChild(stopped);
              ProcessHandle handle = child.processHandle.getNow(null);
              if ((!automaticChildren && !child.frontStopAllowed.get()) || handle == null || !handle.isAlive()
                  || child.stoppedProcessExited()
                  || child.result.isDone() || child.stopIntent) {
                throw new IOException("unexpected descendant termination intent");
              }
              child.stopOwner = owner;
              child.stopIntent = true;
            }
            if (Boolean.TRUE.equals(entry.request().getProperty("observed-child-stop"))) {
              ObjectReference stopped = entry.thread().frame(0).thisObject();
              requireAuthorizedStop(entry, stoppedChild(stopped), stopped);
              stopEventHook.run();
            }
            if (entry.request().getProperty("expected-child-stop") instanceof Child child) {
              requireAuthorizedStop(entry, child, entry.thread().frame(0).thisObject());
              stopEventHook.run();
            }
            if (Boolean.TRUE.equals(entry.request().getProperty("cancellation-interrupt"))) {
              recordCancellationInterrupt(entry.thread());
            }
            if (Boolean.TRUE.equals(entry.request().getProperty("compile-return"))) {
              held = true;
              heldCompile.complete(new HeldCompile(batch, entry.thread()));
            }
            String name = entry.location().declaringType().name() + "#"
                + entry.location().method().name();
            if (TARGETS.contains(name)) {
              observed.add(name + (entry.thread().isVirtual() ? "@virtual" : ""));
            }
          } else if (event instanceof MethodExitEvent exit) {
            if (exit.request().getProperty("child-launch") instanceof Child child) {
              if (exit.method().name().equals("start") && exit.method().signature().equals("()Ljava/lang/Process;")) {
                var returned = (ObjectReference) exit.returnValue();
                var pid = (IntegerValue) returned.getValue(returned.referenceType().fieldByName("pid"));
                if (System.getProperty("os.name").equals("Linux")) {
                  child.linuxProcess = LinuxProcess.read(Path.of("/proc", Integer.toString(pid.value()), "stat"))
                      .orElse(null);
                }
                ProcessHandle.of(pid.value()).ifPresent(child.processHandle::complete);
                child.pid.complete((long) pid.value());
                child.returnedProcess.complete(returned);
                if (automaticChildren && !childStopArmed) {
                  var methods = returned.referenceType().methodsByName("destroyForcibly", "()Ljava/lang/Process;");
                  if (methods.size() != 1) {
                    throw new IOException("child termination method is missing or ambiguous");
                  }
                  var stop = vm.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
                  stop.putProperty("observed-child-stop", Boolean.TRUE);
                  // A daemon can reach this stop while the front's main thread is exiting.
                  stop.setSuspendPolicy(EventRequest.SUSPEND_ALL);
                  stop.enable();
                  childStopArmed = true;
                }
                vm.eventRequestManager().deleteEventRequest(exit.request());
              }
            } else if (Boolean.TRUE.equals(exit.request().getProperty("compile-worker"))) {
              if (exit.method().name().equals("run")) {
                vm.eventRequestManager().deleteEventRequest(exit.request());
                workerFinished = true;
              }
            } else if (exit.method().name().equals("compileForEditor")) {
              exited = true;
            } else {
              throw new IOException("unexpected controlled method exit: " + exit.method());
            }
          } else if (event instanceof VMDeathEvent) {
            died = true;
          } else if (event instanceof VMDisconnectEvent) {
            if (!died) {
              throw new IOException("target VM disconnected before death");
            }
            requireEventTarget();
            return List.copyOf(observed);
          }
        }
        if (!held) {
          batch.resume();
        }
        if (exited) {
          compileExited.complete(null);
        }
        if (workerFinished) {
          workerExited.complete(null);
        }
      }
    } catch (VMDisconnectedException failure) {
      if (!died) {
        throw new IOException("target VM disconnected before death", failure);
      }
      requireEventTarget();
      return List.copyOf(observed);
    }
  }

  private void requireEventTarget() throws IOException {
    if (requireEventSink && !eventTargetPrepared) {
      throw new IOException("engine event target was not prepared");
    }
  }

  /// Rewrites the command before the public start delegates to its copying implementation.
  private void interceptLaunch(BreakpointEvent entry) throws Exception {
    var caller = entry.thread().frame(1).location().declaringType().name() + "#"
        + entry.thread().frame(1).location().method().name();
    if (!caller.equals(descendants.caller())) {
      throw new IOException("unexpected process launch caller: " + caller);
    }
    var builder = entry.thread().frame(0).thisObject();
    var command = (ObjectReference) builder.getValue(builder.referenceType().fieldByName("command"));
    if (!command.referenceType().name().equals("java.util.ArrayList")) {
      throw new IOException("unsupported child command storage");
    }
    var sizeField = command.referenceType().fieldByName("size");
    int size = ((IntegerValue) command.getValue(sizeField)).value();
    var dataField = command.referenceType().fieldByName("elementData");
    var data = (ArrayReference) command.getValue(dataField);
    var actual = new ArrayList<String>();
    for (var value : data.getValues(0, size)) {
      if (!(value instanceof StringReference text)) {
        throw new IOException("non-string child command");
      }
      actual.add(text.value());
    }
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    if (actual.isEmpty() || !actual.getFirst().equals(java)
        || !descendants.commands().contains(actual)) {
      throw new IOException("unexpected child command: " + actual);
    }

    Child child;
    synchronized (children) {
      if (closing) {
        throw new IOException("operation observer is closing");
      }
      child = new Child(automaticChildren && !(holdCompileChild && actual.contains("compile")));
      children.add(child);
    }
    try {
      var rewritten = new ArrayList<>(data.getValues(0, size));
      rewritten.add(1, vm.mirrorOf("-agentlib:jdwp=transport=dt_socket,server=n,suspend=y,"
          + "includevirtualthreads=y,address=" + child.address));
      var replacement = ((ArrayType) data.referenceType()).newInstance(rewritten.size());
      replacement.setValues(rewritten);
      command.setValue(dataField, replacement);
      command.setValue(sizeField, vm.mirrorOf(rewritten.size()));

      var returned = vm.eventRequestManager().createMethodExitRequest();
      returned.addClassFilter("java.lang.ProcessBuilder");
      returned.addThreadFilter(entry.thread());
      returned.putProperty("child-launch", child);
      returned.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      returned.enable();
      childEvents.submit(child::collect);
      launchedChildren.add(child);
    } catch (Exception failure) {
      child.close();
      throw failure;
    }
  }

  /// Identifies Linux process-table entries, including unreaped terminated thread groups.
  record LinuxProcess(long pid, long started, char state, int threads, long flags) {
    static Optional<LinuxProcess> read(Path stat) {
      try {
        return parse(Files.readString(stat));
      } catch (IOException | SecurityException failure) {
        return Optional.empty();
      }
    }

    static Optional<LinuxProcess> parse(String stat) {
      int open = stat.indexOf('(');
      int close = stat.lastIndexOf(')');
      if (open < 2 || close <= open || stat.charAt(open - 1) != ' '
          || close + 1 >= stat.length() || stat.charAt(close + 1) != ' ') {
        return Optional.empty();
      }

      String[] fields = stat.substring(close + 1).strip().split("\\s+");
      int startTimeIndex = 19;
      int threadCountIndex = 17;
      int flagsIndex = 6;
      if (fields.length <= startTimeIndex || fields[0].length() != 1) {
        return Optional.empty();
      }

      try {
        long pid = Long.parseLong(stat.substring(0, open).strip());
        long started = Long.parseLong(fields[startTimeIndex]);
        int threads = Integer.parseInt(fields[threadCountIndex]);
        long flags = Long.parseUnsignedLong(fields[flagsIndex]);
        if (pid <= 0 || started <= 0 || threads <= 0) {
          return Optional.empty();
        }
        return Optional.of(new LinuxProcess(pid, started, fields[0].charAt(0), threads, flags));
      } catch (NumberFormatException failure) {
        return Optional.empty();
      }
    }

    boolean isTerminated(LinuxProcess original) {
      return sameIdentity(original) && threads == 1 && (state == 'Z' || state == 'X');
    }

    boolean sameIdentity(LinuxProcess original) {
      return pid == original.pid && started == original.started;
    }

    boolean isExiting() {
      long exitingFlag = 0x00000004L;
      return (flags & exitingFlag) != 0;
    }
  }

  /// Pins each task's proc inode so numeric task reuse cannot replace an observed task.
  static final class LinuxTaskStats implements AutoCloseable {
    private final List<Path> paths;
    private final List<FileChannel> channels = new ArrayList<>();

    /// Opens all task stats before either pass and closes partial acquisitions on failure.
    LinuxTaskStats(List<Path> paths) throws IOException {
      this.paths = paths;
      try {
        for (Path path : paths) {
          Path stat = path.resolve("stat");
          FileChannel channel = FileChannel.open(stat, StandardOpenOption.READ);
          channels.add(channel);
        }
      } catch (IOException | RuntimeException failure) {
        try {
          close();
        } catch (IOException cleanup) {
          failure.addSuppressed(cleanup);
        }
        throw failure;
      }
    }

    /// Seeking regenerates proc's seq_file output and preserves its original pid reference.
    LinuxProcess read(int index) throws IOException {
      FileChannel channel = channels.get(index);
      long beginning = 0;
      channel.position(beginning);
      var content = new StringWriter();
      Channels.newReader(channel, StandardCharsets.UTF_8).transferTo(content);

      String raw = content.toString();
      LinuxProcess task = LinuxProcess.parse(raw)
          .orElseThrow(() -> new IOException("malformed pinned task stat"));
      Path taskPath = paths.get(index);
      String taskName = taskPath.getFileName().toString();
      if (!Long.toString(task.pid()).equals(taskName)) {
        throw new IOException("pinned task stat identity differs from its directory");
      }
      return task;
    }

    /// Captures each pinned task in the same order as its directory membership.
    List<LinuxProcess> read() throws IOException {
      var tasks = new ArrayList<LinuxProcess>();
      for (int index = 0; index < channels.size(); index++) {
        tasks.add(read(index));
      }
      return List.copyOf(tasks);
    }

    @Override
    public void close() throws IOException {
      IOException failure = null;
      for (FileChannel channel : channels) {
        try {
          channel.close();
        } catch (IOException cleanup) {
          if (failure == null) {
            failure = cleanup;
          } else {
            failure.addSuppressed(cleanup);
          }
        }
      }

      if (failure != null) {
        throw failure;
      }
    }
  }

  /// Proves a complete exact thread group has irreversibly entered kernel exit cleanup.
  record LinuxThreadGroup(List<LinuxProcess> before, List<LinuxProcess> after, LinuxProcess leader) {
    /// Keeps two task passes pinned to stable complete directory membership.
    static Optional<LinuxThreadGroup> read(Path directory, LinuxProcess original) {
      try {
        List<Path> beforePaths;
        try (var paths = Files.list(directory)) {
          beforePaths = paths.sorted().toList();
        }

        try (var stats = new LinuxTaskStats(beforePaths)) {
          List<LinuxProcess> before = stats.read();
          List<Path> afterPaths;
          try (var paths = Files.list(directory)) {
            afterPaths = paths.sorted().toList();
          }
          if (!beforePaths.equals(afterPaths)) {
            return Optional.empty();
          }

          List<LinuxProcess> after = stats.read();
          String leaderName = Long.toString(original.pid());
          Path leaderPath = directory.resolve(leaderName);
          int leaderIndex = beforePaths.indexOf(leaderPath);
          if (leaderIndex < 0) {
            return Optional.empty();
          }
          LinuxProcess leader = stats.read(leaderIndex);
          return Optional.of(new LinuxThreadGroup(before, after, leader));
        }
      } catch (IOException | RuntimeException failure) {
        return Optional.empty();
      }
    }

    /// Every task has stopped userspace permanently, while onExit still waits for kernel cleanup.
    boolean isTerminated(LinuxProcess original) {
      // PF_EXITING is irreversible even while cleanup remains runnable in the kernel.
      if (!leader.sameIdentity(original) || !leader.isExiting()
          || before.isEmpty() || before.size() != after.size()
          || leader.threads() != before.size()) {
        return false;
      }

      long distinctTasks = before.stream().map(LinuxProcess::pid).distinct().count();
      if (distinctTasks != before.size()) {
        return false;
      }

      boolean includesLeader = false;
      for (int index = 0; index < before.size(); index++) {
        LinuxProcess first = before.get(index);
        LinuxProcess second = after.get(index);
        if (!first.sameIdentity(second) || !first.isExiting() || !second.isExiting()
            || first.threads() != before.size() || second.threads() != before.size()) {
          return false;
        }
        includesLeader |= first.sameIdentity(leader);
      }
      return includesLeader;
    }
  }

  /// Keeps the process identity and both liveness observations with the intervening proc read.
  record ProcessExitObservation(long pid, boolean aliveBefore, LinuxProcess original,
      Optional<LinuxProcess> current, Optional<LinuxThreadGroup> group, Optional<LinuxProcess> finalLeader,
      String detail, boolean aliveAfter) {
    static ProcessExitObservation observe(ProcessHandle handle, LinuxProcess original, Path stat) {
      boolean aliveBefore = handle.isAlive();
      Optional<LinuxProcess> current;
      String detail;

      try {
        String content = Files.readString(stat);
        current = LinuxProcess.parse(content);
        detail = current.isPresent() ? "parsed" : "malformed";
      } catch (IOException | SecurityException failure) {
        current = Optional.empty();
        detail = failure.getClass().getName() + ": " + failure.getMessage();
      }

      Optional<LinuxThreadGroup> group = Optional.empty();
      Optional<LinuxProcess> finalLeader = current;
      // A runnable exiting leader needs the same complete pinned proof as any other task.
      if (original != null && original.pid() == handle.pid()
          && current.filter(value -> value.sameIdentity(original)
              && (value.isExiting()
                  || (value.state() == 'Z' || value.state() == 'X') && value.threads() > 1)).isPresent()) {
        group = LinuxThreadGroup.read(stat.resolveSibling("task"), original);
        finalLeader = LinuxProcess.read(stat);
      }

      boolean aliveAfter = handle.isAlive();
      return new ProcessExitObservation(handle.pid(), aliveBefore, original, current, group, finalLeader, detail, aliveAfter);
    }

    boolean isTerminated() {
      return !aliveBefore || !aliveAfter || original != null && original.pid() == pid
          && (current.filter(value -> value.isTerminated(original)).isPresent()
              || finalLeader.filter(value -> value.isTerminated(original)).isPresent()
              || group.filter(value -> value.isTerminated(original)).isPresent());
    }

    /// Task reads enrich a rejected observation and cannot change its acceptance decision.
    String subsequentTasks() {
      Path directory = Path.of("/proc", Long.toString(pid), "task");
      List<Path> before;
      try (var paths = Files.list(directory)) {
        before = paths.sorted().toList();
      } catch (IOException | RuntimeException failure) {
        return "before failed: " + failure;
      }

      var stats = new ArrayList<String>();
      for (Path task : before) {
        try {
          stats.add(task.getFileName() + "=" + Files.readString(task.resolve("stat")).strip());
        } catch (IOException | RuntimeException failure) {
          stats.add(task.getFileName() + "=" + failure);
        }
      }

      String after;
      try (var paths = Files.list(directory)) {
        after = paths.map(path -> path.getFileName().toString()).sorted().toList().toString();
      } catch (IOException | RuntimeException failure) {
        after = "failed: " + failure;
      }
      return "before=" + before.stream().map(path -> path.getFileName().toString()).toList()
          + ", stats=" + stats + ", after=" + after;
    }
  }

  /// One listener belongs to exactly one validated public start and its returned process.
  final class Child implements AutoCloseable {
    private final boolean automaticRelease;
    private final ListeningConnector connector;
    private final Map<String, Connector.Argument> arguments;
    private final String address;
    private final CompletableFuture<Long> pid = new CompletableFuture<>();
    private final CompletableFuture<EventSet> mainEntry = new CompletableFuture<>();
    private final CompletableFuture<List<String>> result = new CompletableFuture<>();
    private final CompletableFuture<ThreadReference> entryThread = new CompletableFuture<>();
    private final CompletableFuture<ProcessHandle> processHandle = new CompletableFuture<>();
    private final CompletableFuture<ObjectReference> returnedProcess = new CompletableFuture<>();
    private volatile LinuxProcess linuxProcess;
    private volatile VirtualMachine target;
    private volatile Runnable disconnectProbe;
    private volatile CompletableFuture<Void> quiescing;
    private boolean closed;
    private boolean listening = true;
    private final AtomicBoolean released = new AtomicBoolean();
    private final AtomicBoolean expectedStop = new AtomicBoolean();
    private final AtomicBoolean frontStopAllowed = new AtomicBoolean();
    private ObjectReference stopOwner;
    private boolean stopIntent;
    private CompletableFuture<HeldCheckpoint> checkpoint;
    private CompletableFuture<Void> compileEntry;
    private ObjectReference originalBound;
    private ObjectReference originalStage;

    private record HeldCheckpoint(EventSet batch, ThreadReference thread, ObjectReference workspace) {}

    record Checkpoint(boolean virtualThread, int generation, boolean compile, boolean metadata, boolean inputs,
        boolean emptyInputs) {}

    record Selection(boolean compile, boolean metadata, boolean inputs) {}

    private enum InputValue { ACTUAL, EMPTY }

    Child(boolean automaticRelease) throws IOException {
      this.automaticRelease = automaticRelease;
      connector = listener();
      arguments = connector.defaultArguments();
      arguments.get("localAddress").setValue("127.0.0.1");
      arguments.get("timeout").setValue(Long.toString(timeout.toMillis()));
      try {
        address = connector.startListening(arguments);
      } catch (Exception failure) {
        throw new IOException("cannot start descendant listener", failure);
      }
    }

    /// Allows only the front's observed termination of this exact returned process at session exit.
    void expectFrontTermination() throws IOException, InterruptedException {
      if (automaticChildren) {
        return;
      }
      ObjectReference returned = await(returnedProcess, "returned child process object");
      ProcessHandle handle = await(processHandle, "returned child process handle");
      if (!handle.isAlive() || stoppedProcessExited() || result.isDone()) {
        throw new IOException("child ended before front termination was expected");
      }
      var methods = returned.referenceType().methodsByName("destroyForcibly", "()Ljava/lang/Process;");
      if (methods.size() != 1) {
        throw new IOException("child termination method is missing or ambiguous");
      }

      var request = vm.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
      request.putProperty("expected-child-stop", this);
      request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      request.enable();
      frontStopAllowed.set(true);
    }

    synchronized void holdNextCompilerEntry() throws IOException {
      if (compileEntry != null) {
        throw new IOException("compiler entry is already armed");
      }

      var types = target.classesByName("org.assemblyengine.engine.Engine");
      if (types.size() != 1) {
        throw new IOException("engine class is missing or ambiguous");
      }
      var methods = types.getFirst().methodsByName("compileForEditor");
      if (methods.size() != 1) {
        throw new IOException("editor compiler is missing or ambiguous");
      }

      compileEntry = new CompletableFuture<>();
      var request = target.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
      request.putProperty("child-compile", Boolean.TRUE);
      request.addCountFilter(1);
      request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      request.enable();
    }

    void awaitCompilerEntry() throws IOException, InterruptedException {
      CompletableFuture<Void> pending;
      synchronized (this) {
        pending = compileEntry;
      }
      if (pending == null) {
        throw new IOException("compiler entry was not armed");
      }
      try {
        await(pending, "child compiler entry");
      } catch (IOException | InterruptedException failure) {
        close();
        throw failure;
      }
      synchronized (this) {
        compileEntry = null;
      }
    }

    /// Arms the next request's view capture after the caller has drained the compile barrier.
    synchronized void holdNextCheckpoint() throws IOException {
      if (checkpoint != null || target == null || !released.get()) {
        throw new IOException("child is not ready for a checkpoint hold");
      }

      var types = target.classesByName("org.assemblyengine.workspace.Workspace");
      if (types.size() != 1) {
        throw new IOException("workspace class is missing or ambiguous");
      }
      var methods = types.getFirst().methodsByName("currentView", "()Ljava/util/concurrent/CompletableFuture;");
      if (methods.size() != 1) {
        throw new IOException("workspace view method is missing or ambiguous");
      }

      checkpoint = new CompletableFuture<>();
      var request = target.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
      request.putProperty("checkpoint", Boolean.TRUE);
      request.addCountFilter(1);
      request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      request.enable();
    }

    /// Replaces only the view reference, retaining the original generation for later controls.
    Checkpoint replaceCheckpoint(Selection selection)
        throws IOException, InterruptedException {
      return replaceCheckpoint(selection, InputValue.ACTUAL);
    }

    /// Exercises a present empty input list independently of the compiler's captured inputs.
    Checkpoint replaceWithEmptyInputs() throws IOException, InterruptedException {
      return replaceCheckpoint(new Selection(true, true, true), InputValue.EMPTY);
    }

    private Checkpoint replaceCheckpoint(Selection selection, InputValue inputValue)
        throws IOException, InterruptedException {
      CompletableFuture<HeldCheckpoint> pending;
      synchronized (this) {
        pending = checkpoint;
      }
      if (pending == null) {
        throw new IOException("checkpoint hold was not armed");
      }

      HeldCheckpoint held;
      try {
        held = await(pending, "checkpoint entry");
      } catch (IOException | InterruptedException failure) {
        close();
        throw failure;
      }

      Future<Checkpoint> operation = childEvents.submit(() -> replaceHeld(held, selection, inputValue));
      try {
        return operation.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
      } catch (TimeoutException failure) {
        close();
        operation.cancel(true);
        throw new IOException("checkpoint replacement timed out", failure);
      } catch (ExecutionException failure) {
        throw new IOException("cannot replace checkpoint", failure.getCause());
      } catch (InterruptedException failure) {
        close();
        operation.cancel(true);
        throw failure;
      }
    }

    private Checkpoint replaceHeld(HeldCheckpoint held, Selection selection, InputValue inputValue) throws Exception {
      try {
        return replace(held, selection, inputValue);
      } catch (Exception failure) {
        try {
          close();
        } catch (IOException cleanup) {
          failure.addSuppressed(cleanup);
        }
        throw failure;
      } finally {
        try {
          held.batch().resume();
        } catch (VMDisconnectedException _) {
          // A failed replacement stops the child before the request can proceed.
        }
        synchronized (this) {
          checkpoint = null;
        }
      }
    }

    private Checkpoint replace(HeldCheckpoint held, Selection selection, InputValue inputValue)
        throws Exception {
      ObjectReference workspace = held.workspace();
      Field viewField = field(workspace, "view");
      ObjectReference view = object(workspace.getValue(viewField));
      ObjectReference stage = object(value(view, "stage"));
      if (!stage.referenceType().name().equals("org.assemblyengine.workspace.Workspace$Ready")) {
        throw new IOException("checkpoint stage is not ready");
      }

      ObjectReference bound = optionalValue(object(value(view, "bound")));
      if (bound == null) {
        throw new IOException("checkpoint is absent");
      }
      if (originalBound != null && !stage.equals(originalStage)) {
        throw new IOException("checkpoint generation changed without a compile barrier");
      }

      if (originalBound == null) {
        bound.disableCollection();
        originalBound = bound;
        try {
          stage.disableCollection();
          originalStage = stage;
        } catch (RuntimeException failure) {
          bound.enableCollection();
          originalBound = null;
          throw failure;
        }
      }

      for (String name : List.of("compile", "metadata", "inputs")) {
        if (optionalValue(object(value(originalBound, name))) == null) {
          throw new IOException("original checkpoint lacks " + name);
        }
      }

      var values = new ArrayList<Value>();
      for (String name : List.of("id", "versions", "sources", "elements", "compile", "metadata",
          "settings", "inputs", "availability")) {
        boolean present = switch (name) {
          case "compile" -> selection.compile();
          case "metadata" -> selection.metadata();
          case "inputs" -> selection.inputs();
          default -> true;
        };
        values.add(present ? value(originalBound, name) : emptyOptional());
      }

      if (inputValue == InputValue.EMPTY) {
        var lists = target.classesByName("java.util.List");
        if (lists.size() != 1 || !(lists.getFirst() instanceof InterfaceType type)) {
          throw new IOException("List class is missing or ambiguous");
        }
        var methods = type.methodsByName("of", "()Ljava/util/List;");
        if (methods.size() != 1) {
          throw new IOException("List.of is missing or ambiguous");
        }
        Value list = type.invokeMethod(held.thread(), methods.getFirst(), List.of(),
            ObjectReference.INVOKE_SINGLE_THREADED);
        values.set(7, construct((ClassType) object(value(view, "bound")).referenceType(),
            held.thread(), List.of(list)));
      }

      ObjectReference replacementBound = construct((ClassType) originalBound.referenceType(), held.thread(), values);
      replacementBound.disableCollection();
      try {
        ObjectReference replacementOptional = construct((ClassType) object(value(view, "bound")).referenceType(),
            held.thread(), List.of(replacementBound));
        replacementOptional.disableCollection();
        try {
          ObjectReference replacementView = construct((ClassType) view.referenceType(), held.thread(),
              List.of(replacementOptional, stage));
          replacementView.disableCollection();
          try {
            target.suspend();
            try {
              if (!view.equals(workspace.getValue(viewField)) || !stage.equals(value(view, "stage"))) {
                throw new IOException("checkpoint generation changed before replacement");
              }
              workspace.setValue(viewField, replacementView);
              if (!replacementView.equals(workspace.getValue(viewField))) {
                throw new IOException("checkpoint view assignment did not persist");
              }
              if (!stage.equals(value(replacementView, "stage"))
                  || !replacementBound.equals(optionalValue(object(value(replacementView, "bound"))))) {
                throw new IOException("checkpoint view fields changed");
              }
              verifyReplacement(replacementBound, values);
            } finally {
              target.resume();
            }
          } finally {
            replacementView.enableCollection();
          }
        } finally {
          replacementOptional.enableCollection();
        }
      } finally {
        replacementBound.enableCollection();
      }

      ObjectReference capturedInputs = optionalValue(object(value(replacementBound, "inputs")));
      boolean empty = capturedInputs != null && ((BooleanValue) capturedInputs.invokeMethod(held.thread(),
          capturedInputs.referenceType().methodsByName("isEmpty", "()Z").getFirst(), List.of(),
          ObjectReference.INVOKE_SINGLE_THREADED)).value();
      int generation = ((IntegerValue) value(stage, "compile")).value();
      return new Checkpoint(held.thread().isVirtual(), generation, selection.compile(), selection.metadata(),
          selection.inputs(), empty);
    }

    private void verifyReplacement(ObjectReference bound, List<Value> expected) throws IOException {
      List<String> names = List.of("id", "versions", "sources", "elements", "compile", "metadata",
          "settings", "inputs", "availability");
      for (int index = 0; index < names.size(); index++) {
        Value actual = value(bound, names.get(index));
        Value wanted = expected.get(index);
        if (List.of("compile", "metadata", "inputs").contains(names.get(index))) {
          actual = value(object(actual), "value");
          wanted = value(object(wanted), "value");
        }
        if (!Objects.equals(actual, wanted)) {
          throw new IOException("checkpoint field changed: " + names.get(index));
        }
      }
    }

    private ObjectReference construct(ClassType type, ThreadReference thread, List<? extends Value> values)
        throws Exception {
      var constructors = type.methodsByName("<init>").stream()
          .filter(method -> method.argumentTypeNames().size() == values.size()).toList();
      if (constructors.size() != 1) {
        throw new IOException("constructor missing or ambiguous: " + type.name());
      }
      return type.newInstance(thread, constructors.getFirst(), values, ObjectReference.INVOKE_SINGLE_THREADED);
    }

    private ObjectReference emptyOptional() throws IOException {
      var types = target.classesByName("java.util.Optional");
      if (types.size() != 1 || types.getFirst().fieldByName("EMPTY") == null) {
        throw new IOException("Optional.EMPTY is missing or ambiguous");
      }
      return object(types.getFirst().getValue(types.getFirst().fieldByName("EMPTY")));
    }

    private ObjectReference optionalValue(ObjectReference optional) throws IOException {
      Value value = value(optional, "value");
      return value == null ? null : object(value);
    }

    private Field field(ObjectReference owner, String name) throws IOException {
      Field field = owner.referenceType().fieldByName(name);
      if (field == null) {
        throw new IOException("missing field " + owner.referenceType().name() + "#" + name);
      }
      return field;
    }

    private Value value(ObjectReference owner, String name) throws IOException {
      return owner.getValue(field(owner, name));
    }

    private ObjectReference object(Value value) throws IOException {
      if (!(value instanceof ObjectReference object)) {
        throw new IOException("expected object reference");
      }
      return object;
    }

    private void releaseOriginal() {
      if (originalBound != null) {
        originalBound.enableCollection();
        if (originalStage != null) {
          originalStage.enableCollection();
        }
        originalBound = null;
        originalStage = null;
      }
    }

    /// Verifies the new ready generation after a real compiler entry and completed barrier.
    void verifyFreshCheckpoint(int previous) throws IOException, InterruptedException {
      CompletableFuture<HeldCheckpoint> pending;
      synchronized (this) {
        pending = checkpoint;
      }
      if (pending == null) {
        throw new IOException("checkpoint hold was not armed");
      }

      HeldCheckpoint held;
      try {
        held = await(pending, "fresh checkpoint entry");
      } catch (IOException | InterruptedException failure) {
        close();
        throw failure;
      }
      try {
        target.suspend();
        try {
          ObjectReference view = object(value(held.workspace(), "view"));
          ObjectReference stage = object(value(view, "stage"));
          if (!stage.referenceType().name().equals("org.assemblyengine.workspace.Workspace$Ready")
              || ((IntegerValue) value(stage, "compile")).value() <= previous) {
            throw new IOException("fresh checkpoint generation did not advance");
          }
          ObjectReference bound = optionalValue(object(value(view, "bound")));
          if (bound == null) {
            throw new IOException("fresh checkpoint is absent");
          }
          for (String name : List.of("compile", "metadata", "inputs")) {
            if (optionalValue(object(value(bound, name))) == null) {
              throw new IOException("fresh checkpoint lacks " + name);
            }
          }
          releaseOriginal();
        } finally {
          target.resume();
        }
      } catch (Exception failure) {
        close();
        throw new IOException("cannot verify fresh checkpoint", failure);
      } finally {
        try {
          held.batch().resume();
        } catch (VMDisconnectedException _) {
          // A failed verification stops the child before the request can proceed.
        }
        synchronized (this) {
          checkpoint = null;
        }
      }
    }

    long pid() throws IOException, InterruptedException {
      return await(pid, "returned child process");
    }

    void awaitEntry() throws IOException, InterruptedException {
      await(mainEntry, "child main entry");
      pid();
      var thread = await(entryThread, "child entry thread");
      try {
        if (!thread.isSuspended() || thread.frame(0).location().codeIndex() != 0) {
          throw new IOException("child main entry is not held before execution");
        }
      } catch (VMDisconnectedException | IncompatibleThreadStateException failure) {
        throw new IOException("child main entry is not held before execution", failure);
      }
    }

    List<String> entries() throws IOException, InterruptedException {
      return await(result, "descendant lifecycle");
    }

    void release() throws IOException, InterruptedException {
      EventSet held = await(mainEntry, "child main entry");
      if (!released.compareAndSet(false, true)) {
        throw new IOException("child main entry was already released");
      }
      held.resume();
    }

    private synchronized void stopListening() throws Exception {
      if (listening) {
        connector.stopListening(arguments);
        listening = false;
      }
    }

    private ProcessExitObservation processExitObservation() {
      ProcessHandle stopped = processHandle.getNow(null);
      if (stopped == null) {
        return null;
      }
      return ProcessExitObservation.observe(stopped, linuxProcess,
          Path.of("/proc", Long.toString(stopped.pid()), "stat"));
    }

    /// A process may disappear between the first liveness observation and its proc read.
    private boolean stoppedProcessExited() {
      ProcessExitObservation observation = processExitObservation();
      return observation != null && observation.isTerminated();
    }

    /// Detaches the debugger and signals when the collector sees the disconnect with a live child.
    Future<List<String>> disconnect(Runnable probe) {
      disconnectProbe = probe;
      target.dispose();
      return result;
    }

    /// Freezes the child and waits until the collector has handled every event the child already
    /// sent, so the authorized stop cannot kill it while an effect entry is still being read.
    void quiesce() throws IOException, InterruptedException {
      VirtualMachine attached = target;
      if (attached == null) {
        return;
      }
      var drained = new CompletableFuture<Void>();
      try {
        attached.suspend();
      } catch (VMDisconnectedException _) {
        // The child ended by itself; its disconnect is classified when the collector sees it.
        return;
      }
      quiescing = drained;
      await(drained, "descendant event drain before stop");
    }

    /// An empty queue after the freeze is complete, because every event sent before the freeze was
    /// queued before the freeze returned and the frozen child sends no more.
    private EventSet nextBatch() throws InterruptedException {
      while (true) {
        CompletableFuture<Void> pending = quiescing;
        EventSet batch = target.eventQueue().remove(QUIESCE_POLL_MILLIS);
        if (batch != null) {
          return batch;
        }
        if (pending != null) {
          pending.complete(null);
        }
      }
    }

    /// A debugger disconnect can precede the operating system's observation of process death.
    private void awaitStoppedProcess(ProcessExitObservation observation) throws Exception {
      ProcessHandle stopped = await(processHandle, "stopped descendant process handle");
      try {
        stopped.onExit().get(Math.min(timeout.toMillis(), STOP_EXIT_LIMIT_MILLIS), TimeUnit.MILLISECONDS);
      } catch (TimeoutException failure) {
        throw new IOException("stopped descendant process exit timed out; process=" + observation
            + ", subsequentTasks=" + (observation == null ? "no process handle" : observation.subsequentTasks()),
            failure);
      }
    }

    /// Acceptance runs independently so the front can finish the same ProcessBuilder.start.
    private void collect() {
      var observed = new ArrayList<String>();
      boolean died = false;
      boolean normalExit = false;
      try {
        synchronized (this) {
          if (closed) {
            throw new IOException("descendant observer closed during attachment");
          }
          target = connector.accept(arguments);
        }
        stopListening();
        var types = new HashSet<String>();
        types.add(descendants.main());
        if (prepareProbe != null) {
          types.add(prepareProbe.type());
        }
        for (String operation : TARGETS) {
          types.add(operation.substring(0, operation.indexOf('#')));
        }
        if (effects != null) {
          types.addAll(SessionEffects.targetClasses());
          types.add("java.lang.ProcessBuilder");
          types.add("java.lang.Runtime");
        }
        for (String type : types) {
          var prepare = target.eventRequestManager().createClassPrepareRequest();
          prepare.addClassFilter(type);
          prepare.setSuspendPolicy(EventRequest.SUSPEND_ALL);
          prepare.enable();
        }
        if (effects != null) {
          for (ReferenceType type : target.allClasses()) {
            if (type.isPrepared() && (SessionEffects.targetClasses().contains(type.name())
                || type.name().equals("java.lang.ProcessBuilder") || type.name().equals("java.lang.Runtime"))) {
              SessionEffects.arm(target, type);
              armChildLaunchGuard(target, type);
              armChildExitGuard(target, type);
            }
          }
        }
        var uncaught = target.eventRequestManager().createExceptionRequest(null, false, true);
        uncaught.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        uncaught.enable();

        while (true) {
          var batch = nextBatch();
          boolean held = false;
          for (var event : batch) {
            if (event instanceof ClassPrepareEvent prepared) {
              try {
                var type = prepared.referenceType();
                if (effects != null) {
                  SessionEffects.arm(target, type);
                  armChildLaunchGuard(target, type);
                  armChildExitGuard(target, type);
                }

                for (var method : type.methods()) {
                  String name = type.name() + "#" + method.name();
                  if (TARGETS.contains(name) || type.name().equals(descendants.main())
                      && method.name().equals("main") && method.signature().equals("([Ljava/lang/String;)V")
                      || prepareProbe != null && type.name().equals(prepareProbe.type()) && method.name().equals("run")) {
                    var request = target.eventRequestManager().createBreakpointRequest(method.location());
                    request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
                    if (prepareProbe != null && type.name().equals(prepareProbe.type())) {
                      prepareProbe.hook().accept(target);
                    }
                    request.enable();
                  }
                }
              } catch (VMDisconnectedException failure) {
                if (!expectedStop.get() || !stoppedProcessExited()) {
                  throw failure;
                }
                // A terminated child cannot execute newly prepared methods. Drain its remaining events.
              }
            } else if (event instanceof BreakpointEvent entry) {
              String name = entry.location().declaringType().name() + "#" + entry.location().method().name();
              if (Boolean.TRUE.equals(entry.request().getProperty("unexpected-child-launch"))) {
                throw new IOException("descendant attempted an unobserved process launch");
              } else if (Boolean.TRUE.equals(entry.request().getProperty("child-exit"))) {
                int status = ((IntegerValue) entry.thread().frame(0).getArgumentValues().getFirst()).value();
                if (status != descendants.expectedExit() || entry.location().method().name().equals("halt")) {
                  throw new IOException("descendant attempted abnormal exit: " + status);
                }
                normalExit = true;
              } else if (Boolean.TRUE.equals(entry.request().getProperty("session-effect"))) {
                if (prepareProbe != null && name.equals("java.io.FileOutputStream#open")) {
                  prepareProbe.effectHook().run();
                }
                String effect = effects.observe(entry, await(pid, "descendant process id"));
                if (effect != null) {
                  observed.add("child: " + effect);
                }
              } else if (Boolean.TRUE.equals(entry.request().getProperty("child-compile"))) {
                synchronized (this) {
                  if (compileEntry == null || !compileEntry.complete(null)) {
                    throw new IOException("unexpected child compiler entry");
                  }
                }
              } else if (Boolean.TRUE.equals(entry.request().getProperty("checkpoint"))) {
                CompletableFuture<HeldCheckpoint> pending;
                synchronized (this) {
                  pending = checkpoint;
                }
                if (pending == null || !pending.complete(new HeldCheckpoint(batch, entry.thread(),
                    entry.thread().frame(0).thisObject()))) {
                  throw new IOException("unexpected checkpoint entry");
                }
                held = true;
              } else if (name.equals(descendants.main() + "#main")) {
                entryThread.complete(entry.thread());
                mainEntry.complete(batch);
                if (automaticRelease) {
                  released.set(true);
                } else {
                  held = true;
                }
              } else {
                observed.add(name + (entry.thread().isVirtual() ? "@virtual" : ""));
              }
            } else if (event instanceof ExceptionEvent failure) {
              throw new IOException("uncaught descendant exception: " + failure.exception().referenceType().name());
            } else if (event instanceof VMDeathEvent) {
              died = true;
            } else if (event instanceof VMDisconnectEvent) {
              boolean stopAuthorized = expectedStop.get();
              ProcessExitObservation observation = processExitObservation();
              boolean stoppedExited = observation != null && observation.isTerminated();
              if (stopAuthorized && !stoppedExited && disconnectProbe != null) {
                disconnectProbe.run();
              }
              boolean entered = mainEntry.isDone();
              boolean identified = pid.isDone();
              boolean entryReleased = released.get();
              if ((!died && !stopAuthorized)
                  || !entered || !identified || !entryReleased
                  || effects != null && (descendants.main().equals("org.assemblyengine.cli.ServeChild")
                      || descendants.expectedExit() != 0)
                      && !normalExit && !stopAuthorized) {
                throw new IOException("incomplete descendant lifecycle: died=" + died
                    + ", expectedStop=" + stopAuthorized + ", stoppedExited=" + stoppedExited
                    + ", mainEntry=" + entered + ", pid=" + identified + ", released=" + entryReleased
                    + ", normalExit=" + normalExit + ", process=" + observation
                    + ", subsequentTasks=" + (observation == null ? "no process handle" : observation.subsequentTasks()));
              }
              if (stopAuthorized) {
                awaitStoppedProcess(observation);
              }
              result.complete(List.copyOf(observed));
              return;
            }
          }
          if (!held) {
            try {
              batch.resume();
            } catch (VMDisconnectedException failure) {
              if (!expectedStop.get()) {
                throw failure;
              }
              // EventQueue still delivers queued observations before its terminal disconnect event.
            }
          }
        }
      } catch (Exception failure) {
        mainEntry.completeExceptionally(failure);
        synchronized (this) {
          if (checkpoint != null) {
            checkpoint.completeExceptionally(failure);
          }
          if (compileEntry != null) {
            compileEntry.completeExceptionally(failure);
          }
        }
        result.completeExceptionally(failure);
      } finally {
        CompletableFuture<Void> ended = quiescing;
        if (ended != null) {
          ended.complete(null);
        }
        try {
          stopListening();
        } catch (Exception failure) {
          result.completeExceptionally(failure);
        }
      }
    }

    @Override
    public synchronized void close() throws IOException {
      try {
        closed = true;
        stopListening();
        if (target != null) {
          try {
            releaseOriginal();
            target.exit(1);
          } catch (VMDisconnectedException _) {
            // An orderly child may already have disconnected.
          }
        }
        ProcessHandle recorded = processHandle.getNow(null);
        if (recorded != null && recorded.isAlive()) {
          recorded.destroyForcibly();
          recorded.onExit().get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
      } catch (InterruptedException failure) {
        Thread.currentThread().interrupt();
        throw new IOException("interrupted while stopping descendant observer", failure);
      } catch (Exception failure) {
        throw new IOException("cannot stop descendant observer", failure);
      }
    }
  }

  /// Installs every method-entry breakpoint before any thread can use the prepared class.
  private static void armChildExitGuard(VirtualMachine target, ReferenceType type) throws IOException {
    if (!type.name().equals("java.lang.Runtime")) {
      return;
    }
    for (String name : List.of("exit", "halt")) {
      var methods = type.methodsByName(name, "(I)V");
      if (methods.size() != 1 || methods.getFirst().isNative() || methods.getFirst().isAbstract()) {
        throw new IOException("descendant exit target is missing or ambiguous: " + name);
      }
      var request = target.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
      request.putProperty("child-exit", Boolean.TRUE);
      request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
      request.enable();
    }
  }

  /// Installs every method-entry breakpoint before any thread can use the prepared class.
  private static void armChildLaunchGuard(VirtualMachine target, ReferenceType type) throws IOException {
    if (!type.name().equals("java.lang.ProcessBuilder")) {
      return;
    }
    var methods = type.methodsByName("start", "()Ljava/lang/Process;");
    if (methods.size() != 1) {
      throw new IOException("descendant process launch target is missing or ambiguous");
    }
    var request = target.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
    request.putProperty("unexpected-child-launch", Boolean.TRUE);
    request.setSuspendPolicy(EventRequest.SUSPEND_ALL);
    request.enable();
  }

  private void arm(ReferenceType type) throws IOException {
    if (!prepared.add(type)) {
      return;
    }
    if (effects != null) {
      SessionEffects.arm(vm, type);
      if (type.name().equals("org.assemblyengine.cli.EventSink")) {
        eventTargetPrepared = true;
      }
    }

    if (descendants != null && type.name().equals("java.lang.ProcessBuilder")) {
      var method = type.methodsByName("start", "()Ljava/lang/Process;").getFirst();
      var request = vm.eventRequestManager().createBreakpointRequest(method.location());
      request.putProperty("child-launch", Boolean.TRUE);
      request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      request.enable();
    }

    if (descendants != null && type.name().equals("org.assemblyengine.serve.Child")) {
      var methods = type.methodsByName("end", "()V");
      if (methods.size() != 1 || type.fieldByName("process") == null) {
        throw new IOException("child termination intent is missing or ambiguous");
      }
      var request = vm.eventRequestManager().createBreakpointRequest(methods.getFirst().location());
      request.putProperty("child-stop-intent", Boolean.TRUE);
      request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
      request.enable();
    }

    if (type.name().equals("org.assemblyengine.engine.Engine")) {
      var methods = type.methodsByName("compileForEditor");
      if (!vm.canGetBytecodes() || methods.size() != 1) {
        throw new IOException("editor compiler return observation is unavailable");
      }
      editorCompile.complete(methods.getFirst());
    }

    for (String target : TARGETS) {
      String prefix = type.name() + "#";
      if (!target.startsWith(prefix)) {
        continue;
      }
      var methods = type.methodsByName(target.substring(prefix.length()));
      if (methods.isEmpty()) {
        throw new IOException("operation method is absent: " + target);
      }
      for (var method : methods) {
        var request = vm.eventRequestManager().createBreakpointRequest(method.location());
        request.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
        request.enable();
      }
    }
  }

  @Override
  public void close() throws IOException {
    boolean interrupted = Thread.interrupted();
    IOException problem = null;
    try {
      synchronized (children) {
        closing = true;
        for (Child child : children) {
          try {
            child.close();
          } catch (IOException failure) {
            problem = failure;
          }
        }
      }
      if (process.isAlive()) {
        process.destroyForcibly();
        try {
          if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
            problem = new IOException("observed process could not be stopped");
          }
        } catch (InterruptedException failure) {
          interrupted = true;
          problem = new IOException("interrupted while stopping observed process", failure);
        }
      }
      try {
        vm.dispose();
      } catch (VMDisconnectedException _) {
        // A normally terminated target is already disconnected.
      }
    } finally {
      childEvents.shutdownNow();
      try {
        if (!childEvents.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS) && problem == null) {
          problem = new IOException("descendant collectors could not be stopped");
        }
      } catch (InterruptedException failure) {
        interrupted = true;
        problem = new IOException("interrupted while stopping descendant collectors", failure);
      }
      events.shutdownNow();
      try {
        if (!events.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS) && problem == null) {
          problem = new IOException("operation observer could not be stopped");
        }
      } catch (InterruptedException failure) {
        interrupted = true;
        if (problem == null) {
          problem = new IOException("interrupted while stopping operation observer", failure);
        }
      } finally {
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }
    if (problem != null) {
      throw problem;
    }
  }
}
