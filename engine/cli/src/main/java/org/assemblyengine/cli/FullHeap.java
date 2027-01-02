package org.assemblyengine.cli;

import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.OperatingSystemMXBean;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.jspecify.annotations.Nullable;

/// What `ae` says when a command that runs once fills its Java heap: how much it had, and the way
/// out. The text is part of the command line's contract.
///
/// All of it is built as soon as the command line has been read, since building it with a full heap
/// can fail.
final class FullHeap {
  static final String INVARIANT = "fits-in-memory";
  private static final String RENDER_INVARIANT = "render-fits-in-memory";
  private static final String SETTING = "AE_PLAN_MAX_HEAP";
  private static final String SMALLER = "Use a snapshot of a smaller area.";

  /// The summary of the report of a solve whose helper process filled its heap. The report is saved
  /// with the job, so it names neither a limit nor a setting, which depend on the computer.
  static final String SOLVER = "The solver ran out of memory. " + SMALLER;

  private static final int MIB_SHIFT = 20;
  private static final int MIB_PER_GIB = 1024;

  // Set once, by the process of a command that runs once. Every other use of these classes, such as
  // an editor session or a test that runs `ae` in its own JVM, keeps Java's words.
  private static volatile @Nullable Prepared prepared;

  /// What this process says, and the streams it says it on.
  private record Prepared(FullHeap full, PrintStream out, PrintStream err) {}

  /// Whether the command can be given more memory with [#SETTING].
  private enum Advice {
    SETTING_OR_SMALLER_AREA,
    SMALLER_AREA
  }

  private final String limitAndWayOut;
  private final Event.Fault.Engine fault;
  private final byte[] line;
  private final byte[] failedEvent;

  /// Builds every text. `rendering` says whether the command writes events that a program reads,
  /// `limit` is the most the heap may hold and `machine` the memory of the computer, both in bytes.
  private FullHeap(Advice advice, Rendering rendering, long limit, long machine) {
    String used = "This command used all of its " + (limit >> MIB_SHIFT) + " MiB of Java memory.";

    // Twice the limit must fit the computer. Halving its memory instead cannot overflow.
    String wayOut =
        advice == Advice.SETTING_OR_SMALLER_AREA && limit <= machine / 2
            ? "Run it again with more, for example "
                + SETTING
                + "="
                + size(2 * limit)
                + ", but less than this computer has, or use a snapshot of a smaller area."
            : SMALLER;

    limitAndWayOut = used + " " + wayOut;
    fault =
        new Event.Fault.Engine(INVARIANT, used + " A large snapshot is the usual cause. " + wayOut);
    line = (Lines.fault(fault) + "\n").getBytes(StandardCharsets.UTF_8);
    failedEvent = rendering == Rendering.JSON ? failed(fault) : new byte[0];
  }

  /// A heap size as Java's `-Xmx` takes it.
  private static String size(long bytes) {
    long mib = bytes >> MIB_SHIFT;
    return mib % MIB_PER_GIB == 0 ? mib / MIB_PER_GIB + "g" : mib + "m";
  }

  /// The bytes of the `failed` event of a fault, as the command's own events are written.
  private static byte[] failed(Event.Fault fault) {
    var bytes = new ByteArrayOutputStream();
    var out = new PrintStream(bytes, false, StandardCharsets.UTF_8);
    new EventSink(Rendering.JSON, InputStream.nullInputStream(), out, out)
        .emit(new Event.Failed(fault));
    out.flush();
    return bytes.toByteArray();
  }

  /// What a command line's process says about a full heap, or nothing for `ae lsp` and `ae serve`,
  /// which run many requests in one process.
  static Optional<FullHeap> of(Invocation invocation, long limit, long machine) {
    if (!(invocation instanceof Invocation.Run run)) {
      return Optional.of(new FullHeap(Advice.SMALLER_AREA, Rendering.TEXT, limit, machine));
    }
    SiteCommand command = run.command();
    if (command instanceof LspCommand || command instanceof ServeCommand) return Optional.empty();

    boolean batch = command instanceof BatchCommand;
    Advice advice =
        batch || command instanceof PlanCommand
            ? Advice.SETTING_OR_SMALLER_AREA
            : Advice.SMALLER_AREA;
    // The standard output of a batch carries its replies, and no event of its own.
    Rendering events = batch ? Rendering.TEXT : run.rendering();
    return Optional.of(new FullHeap(advice, events, limit, machine));
  }

  /// Builds the text for this process, before the command line's command runs. `out` and `err` are
  /// the process's own streams.
  static void prepare(Invocation invocation, PrintStream out, PrintStream err) {
    long limit =
        Long.parseLong(
            ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class)
                .getVMOption("MaxHeapSize")
                .getValue());
    long machine =
        ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class).getTotalMemorySize();
    of(invocation, limit, machine).ifPresent(full -> prepared = new Prepared(full, out, err));
  }

  /// Whether this is Java saying that the heap is full, and not another error about memory such as
  /// a thread it cannot start. Allocates nothing.
  static boolean is(@Nullable Throwable thrown) {
    if (!(thrown instanceof OutOfMemoryError)) return false;
    String message = thrown.getMessage();
    return message != null
        && (message.startsWith("Java heap space") || message.equals("GC overhead limit exceeded"));
  }

  /// Writes what was built for a full heap, and says whether it did. Allocates nothing, so the
  /// handler of what nothing caught can call it first.
  static boolean report(Throwable thrown) {
    Prepared process = prepared;
    if (process == null || !is(thrown)) return false;
    process.full().write(process.out(), process.err());
    return true;
  }

  /// Writes the line, and then the event of a command that writes events, which are empty bytes for
  /// one that does not.
  void write(PrintStream out, PrintStream err) {
    err.write(line, 0, line.length);
    err.flush();
    out.write(failedEvent, 0, failedEvent.length);
    out.flush();
  }

  /// The fault of a full heap in this process, for a command that reports its own failures.
  static Optional<Event.Fault> fault(Throwable thrown) {
    Prepared process = prepared;
    return process == null ? Optional.empty() : process.full().faultOf(thrown);
  }

  /// A full heap, or the renderer's fault for one, which keeps its words on what did not fit.
  Optional<Event.Fault> faultOf(Throwable thrown) {
    if (is(thrown)) return Optional.of(fault);
    if (thrown instanceof EngineFault render
        && render.invariant().equals(RENDER_INVARIANT)
        && is(render.getCause())) {
      return Optional.of(
          new Event.Fault.Engine(RENDER_INVARIANT, render.getMessage() + ". " + limitAndWayOut));
    }
    return Optional.empty();
  }
}
