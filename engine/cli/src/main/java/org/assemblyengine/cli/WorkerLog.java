package org.assemblyengine.cli;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Routes authoring output to standard error or a bounded log during a solver call.
final class WorkerLog extends OutputStream {
  private static final int LIMIT = 16777216;
  private static final byte[] CUT =
      "output cut at 16777216 bytes\n".getBytes(StandardCharsets.US_ASCII);
  private final OutputStream error;
  // Set on a thread that works beside the jobs and inherited by the threads it starts, so that what
  // they print stays out of the log of whichever job happens to be running.
  private final InheritableThreadLocal<Boolean> apart = new InheritableThreadLocal<>();
  private static final InheritableThreadLocal<Object> ORIGIN = new InheritableThreadLocal<>();
  private @Nullable Object current;
  private Destination destination = new Destination.Outside();
  private Status status = new Status.Healthy();

  /// Retains failures that a PrintStream otherwise reports only through its error flag.
  private sealed interface Status {
    /// Every output operation has succeeded.
    record Healthy() implements Status {}

    /// The output cannot be treated as a completed job log.
    record Failed(IOException cause) implements Status {}
  }

  /// The active output destination, with a job's exact retained byte count.
  private sealed interface Destination {
    /// Authoring output outside a solver call reaches the front's standard error.
    record Outside() implements Destination {}

    /// An open job log and the payload bytes it has retained.
    record Job(OutputStream output, int size) implements Destination {}
  }

  WorkerLog(OutputStream error) {
    this.error = error;
  }

  /// Sends what the calling thread writes, and any thread it starts from now on, to standard error,
  /// whether or not a job's log is open. Threads of the common fork join pool inherit nothing.
  void keepApart() {
    apart.set(Boolean.TRUE);
  }

  /// A standalone request and its threads share one identity. A thread left behind by a previous
  /// request can still print, but its output belongs outside the next job's log.
  synchronized void isolate() {
    current = new Object();
    ORIGIN.set(current);
  }

  private boolean outside() {
    // Common-pool threads can have no inherited identity. Joined work still belongs to the job.
    var origin = ORIGIN.get();
    return apart.get() != null || (current != null && origin != null && !origin.equals(current));
  }

  /// Opens a fresh log only after the front has acknowledged the job's registration.
  synchronized void begin(Path directory) throws IOException {
    if (status instanceof Status.Failed failed) throw failed.cause();
    if (destination instanceof Destination.Job)
      throw new IllegalStateException("job log already open");
    int size = 0;
    destination = new Destination.Job(Files.newOutputStream(directory.resolve("worker.log")), size);
  }

  /// Restores standard error before any later authoring callback runs.
  synchronized void end() throws IOException {
    if (destination instanceof Destination.Job job) {
      destination = new Destination.Outside();
      job.output().close();
    }
    if (status instanceof Status.Failed failed) throw failed.cause();
  }

  @Override
  public void write(int value) throws IOException {
    write(new byte[] {(byte) value});
  }

  @Override
  public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
    Objects.checkFromIndexSize(offset, length, bytes.length);
    // Written past the status, which speaks for the job's log alone.
    if (outside()) {
      error.write(bytes, offset, length);
      return;
    }
    if (status instanceof Status.Failed failed) throw failed.cause();
    try {
      switch (destination) {
        case Destination.Outside _ -> error.write(bytes, offset, length);
        case Destination.Job job -> {
          int count = Math.min(length, LIMIT - job.size());
          if (count == 0) return;
          job.output().write(bytes, offset, count);
          int size = job.size() + count;
          if (size == LIMIT) job.output().write(CUT);
          destination = new Destination.Job(job.output(), size);
        }
      }
    } catch (IOException thrown) {
      status = new Status.Failed(thrown);
      throw thrown;
    }
  }

  @Override
  public synchronized void flush() throws IOException {
    if (outside()) {
      error.flush();
      return;
    }
    if (status instanceof Status.Failed failed) throw failed.cause();
    try {
      switch (destination) {
        case Destination.Outside _ -> error.flush();
        case Destination.Job job -> job.output().flush();
      }
    } catch (IOException thrown) {
      status = new Status.Failed(thrown);
      throw thrown;
    }
  }

  @Override
  public synchronized void close() throws IOException {
    // Closing a writer inherited from an old job must not close the current job's log.
    if (!outside()) end();
  }
}
