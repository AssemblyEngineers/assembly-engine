package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Writes the lines of a stream answer to a connection, one at a time, and gives up on a connection
/// that stops taking them.
///
/// A line is asked for only after the one before it is whole on the connection, so the writer holds
/// at most one line and a client that reads slowly makes the mod wait, never queue. The bytes of a
/// line go to the connection in slices on a thread of their own, because a write to a connection
/// whose client has stopped reading blocks, and the thread that serves the request must not. When a
/// slice is not taken within the timeout, or the server begins to stop while the writer waits, the
/// writer interrupts that thread, which closes the connection, and writes nothing more, an end
/// frame included: there is no way to tell a client that cannot read.
final class StreamWriter {
  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final int SLICE_BYTES = 64 * 1024;

  private final OutputStream out;
  private final ExecutorService writers;
  private final StreamTimings timings;
  private final BooleanSupplier stopping;
  private final StreamTrace trace;

  /// A writer over a connection's output, with the threads that write to it, how long it waits on
  /// them, whether the server has begun to stop, and the trace of what it does.
  StreamWriter(
      OutputStream out,
      ExecutorService writers,
      StreamTimings timings,
      BooleanSupplier stopping,
      StreamTrace trace) {
    this.out = out;
    this.writers = writers;
    this.timings = timings;
    this.stopping = stopping;
    this.trace = trace;
  }

  /// Writes the lines of the source, whose status line has just been sent, until it has no more or
  /// the connection cannot take one.
  void run(FrameSource source) {
    trace.step("status 200");
    Optional<FrameSource.Line> line = source.next();
    while (line.isPresent() && write(line.get())) {
      line = source.next();
    }
  }

  /// Writes one line, and records that it is whole on the connection.
  private boolean write(FrameSource.Line line) {
    byte[] bytes = line.text().getBytes(StandardCharsets.UTF_8);
    for (int from = 0; from < bytes.length; from += SLICE_BYTES) {
      if (!take(bytes, from, Math.min(SLICE_BYTES, bytes.length - from))) {
        return false;
      }
    }

    trace.step(line.written());
    return true;
  }

  /// Hands a slice to the connection and waits until it has taken all of it, the client has closed
  /// the connection, or the writer must give up.
  private boolean take(byte[] bytes, int from, int length) {
    Future<?> taken;
    try {
      taken = writers.submit(() -> push(bytes, from, length));
    } catch (RejectedExecutionException e) {
      trace.step("server stopped");
      return false;
    }

    long looks = 0;
    while (true) {
      try {
        taken.get(timings.poll().toNanos(), TimeUnit.NANOSECONDS);
        return true;
      } catch (TimeoutException e) {
        looks++;
        if (looks == 1) {
          trace.step("stalled");
        }
        if (stopping.getAsBoolean()) {
          return giveUp(taken, "server stopped");
        }
        if (looks >= timings.looksToGiveUp()) {
          return giveUp(taken, "timed out");
        }
      } catch (ExecutionException e) {
        trace.step("closed");
        return false;
      } catch (InterruptedException e) {
        // The server is stopping and has interrupted the thread that serves this request.
        Thread.currentThread().interrupt();
        return giveUp(taken, "server stopped");
      }
    }
  }

  /// Closes the connection by interrupting the write, which closes the channel it is blocked on.
  private boolean giveUp(Future<?> taken, String step) {
    taken.cancel(true);
    LOG.warn("A stream was closed with no end frame: {}", step);
    trace.step(step);
    return false;
  }

  /// Writes a slice to the connection, which blocks while the client does not read.
  private void push(byte[] bytes, int from, int length) {
    try {
      out.write(bytes, from, length);
      out.flush();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
