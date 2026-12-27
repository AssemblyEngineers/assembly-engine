package org.assemblyengine.cli;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.util.function.ToIntFunction;

/// A pipe can lose its reader while the session is idle. A write would discover this but would also
/// put unsolicited bytes on a healthy pipe. Check for a hangup without writing anything.
final class BatchOutput {
  private static final int STDOUT = 1;
  private static final short POLLOUT = 4;
  private static final int DISCONNECTED = 8 | 16 | 32; // POLLERR, POLLHUP, POLLNVAL

  private BatchOutput() {}

  /// The Darwin ABI takes an unsigned int count.
  public interface Darwin {
    /// Poll one or more descriptors without waiting for readiness.
    int poll(MemorySegment descriptors, int count, int timeout);
  }

  /// The Linux ABI takes an unsigned long count on its 64-bit targets.
  public interface Linux {
    /// Poll one or more descriptors without waiting for readiness.
    int poll(MemorySegment descriptors, long count, int timeout);
  }

  /// The launcher grants native access to the CLI on both supported systems.
  static void watch(Runnable ended) throws IOException {
    var poll = bind();
    Thread.ofPlatform().daemon().name("ae-batch-reader").start(() -> monitor(poll, ended));
  }

  /// Bind the host's poll signature with a count of one and no wait.
  private static ToIntFunction<MemorySegment> bind() throws IOException {
    // Darwin's nfds_t is an unsigned int. Linux uses an unsigned long on its 64-bit targets.
    if (System.getProperty("os.name").startsWith("Mac")) {
      var poll =
          StoreDescriptor.Calls.bind(
                  Darwin.class,
                  "poll",
                  FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT))
              .get();
      return fd -> poll.poll(fd, 1, 0);
    }
    var poll =
        StoreDescriptor.Calls.bind(
                Linux.class, "poll", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_LONG, JAVA_INT))
            .get();
    return fd -> poll.poll(fd, 1, 0);
  }

  /// A writable pipe returns immediately, so space the probes. Darwin requires POLLOUT even though
  /// we only look at the error bits.
  private static void monitor(ToIntFunction<MemorySegment> poll, Runnable ended) {
    try (var arena = Arena.ofConfined()) {
      var fd = arena.allocate(8, 4);
      fd.set(JAVA_INT, 0, STDOUT);
      fd.set(JAVA_SHORT, 4, POLLOUT);
      while (true) {
        int ready = poll.applyAsInt(fd);
        if (ready > 0 && (fd.get(JAVA_SHORT, 6) & DISCONNECTED) != 0) break;
        Thread.sleep(100);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    } finally {
      ended.run();
    }
  }
}
