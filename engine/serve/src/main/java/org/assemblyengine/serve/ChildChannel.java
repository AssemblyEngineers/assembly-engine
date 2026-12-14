package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.jspecify.annotations.Nullable;

/// A child process's end of its pipe to the front.
///
/// The child asks for each input when it is ready for it, so what the front still holds is what the
/// child has not taken, and the front can answer, cancel or drop it there. The messages the child
/// sends the client and the reports it gives the front share one pipe and are written whole, one at
/// a time, from any thread.
public final class ChildChannel {
  /// Whether already-read deliveries may be drained after termination.
  private enum End {
    CLEAN,
    FAILURE
  }

  /// Whether interrupting a wait ends the pipe or only marks the compile worker interrupted.
  private enum Interrupt {
    TERMINATE,
    PRESERVE
  }

  /// Whether a compile report is waiting for its turn before or after handling an interrupt.
  enum CompileWriteWait {
    INITIAL,
    AFTER_INTERRUPT
  }

  private final InputStream input;
  private final OutputStream output;
  private final ControlTransfer.Writer controls;
  private final IntUnaryOperator currentLength;
  private final @Nullable Consumer<CompileWriteWait> compileWriteWait;
  // Read and written only by the thread that takes, which is one thread.
  private boolean asked;
  private final Object state = new Object();
  private final ArrayDeque<Delivery> deliveries = new ArrayDeque<>();
  private boolean reading;
  private boolean readPermit;
  private boolean writing;
  private @Nullable IOException failure;
  private boolean cleanEnd;
  private Controls.@Nullable BoundAck pending;
  private boolean acknowledged;
  private Controls.@Nullable JobAck pendingJob;
  private boolean jobAcknowledged;

  /// The channel over the child's standard input and the stream the protocol writes on.
  public ChildChannel(InputStream input, OutputStream output) {
    this(input, output, IntUnaryOperator.identity());
  }

  /// Uses the supplied current length when checking scalar representability.
  ChildChannel(InputStream input, OutputStream output, IntUnaryOperator currentLength) {
    this(input, output, currentLength, null);
  }

  /// Lets tests observe which wait a compile report reaches while the channel owns its monitor.
  ChildChannel(
      InputStream input,
      OutputStream output,
      IntUnaryOperator currentLength,
      @Nullable Consumer<CompileWriteWait> compileWriteWait) {
    this.input = input;
    this.output = output;
    this.currentLength = currentLength;
    this.compileWriteWait = compileWriteWait;
    this.controls = new ControlTransfer.Writer(output);
  }

  /// Asks the front for the next input, unless an ask is still unanswered, and waits for it. Empty
  /// once the front has closed the pipe.
  public Optional<Delivery> take() throws IOException {
    try {
      return takeNext();
    } catch (IOException cause) {
      synchronized (state) {
        if (cleanEnd) {
          return takeNext();
        }
      }
      terminate(cause);
      throw cause;
    }
  }

  /// Takes an ordinary input while the reader handles acknowledgments.
  private Optional<Delivery> takeNext() throws IOException {
    if (!asked) {
      boolean open;
      synchronized (state) {
        IOException terminalFailure = failure;
        if (terminalFailure != null && (!cleanEnd || deliveries.isEmpty())) {
          if (cleanEnd) {
            return Optional.empty();
          }
          throw terminalFailure;
        }
        open = terminalFailure == null;
      }
      if (open) {
        control(Controls.take());
        synchronized (state) {
          readPermit = true;
          state.notifyAll();
        }
      }
      asked = true;
    }
    Delivery delivery;
    synchronized (state) {
      startReader();
      awaitState(() -> deliveries.isEmpty() && failure == null);
      if (failure != null && !cleanEnd) {
        throw failure;
      }
      if (deliveries.isEmpty()) {
        return Optional.empty();
      }
      delivery = deliveries.removeFirst();
      state.notifyAll();
    }
    // The retained snapshot comes before the input it is current for, and answers no ask.
    asked = delivery instanceof Delivery.Retained || delivery instanceof Delivery.Completed;
    return Optional.of(delivery);
  }

  /// Sends a message to the client.
  public void send(JsonObject message) throws IOException {
    acquireOutput(Interrupt.TERMINATE);
    try {
      Frames.writeMessage(output, CanonicalJson.write(message));
      checkWriteCompleted();
    } catch (IOException cause) {
      terminate(cause);
      throw cause;
    } finally {
      releaseOutput();
    }
  }

  /// Reports the worker's open session before its response.
  public void toolOpened(String session) throws IOException {
    control(Controls.toolSession(new JsonString(session)));
  }

  /// Reports the end of the worker's session before its response.
  public void toolClosed() throws IOException {
    control(Controls.toolSession(JsonNull.NULL));
  }

  /// Reports a failed tool call before the worker stops taking input.
  public void toolFailed() throws IOException {
    control(Controls.toolFailed());
  }

  /// Reports that a taken tool request is beginning its call.
  public void toolCalling(JsonValue request) throws IOException {
    control(Controls.toolCalling(request));
  }

  /// Waits until the front has recorded this job before its directory can be created.
  public void registerJob(JsonValue request, String job) throws IOException {
    awaitJobAck(
        Controls.jobRegister(request, job), new Controls.JobAck(Controls.Kind.JOB_ACK, job));
  }

  /// Waits for the front to invalidate this result before its directory is removed.
  public void beginJobDiscard(String job) throws IOException {
    awaitJobAck(Controls.jobDiscard(job), new Controls.JobAck(Controls.Kind.JOB_DISCARD_ACK, job));
  }

  /// Both changes of directory ownership require permission from the front before touching files.
  private void awaitJobAck(JsonObject report, Controls.JobAck expected) throws IOException {
    synchronized (state) {
      checkOpen();
      if (pendingJob != null) throw new IOException("a job acknowledgment is already pending");
      pendingJob = expected;
      jobAcknowledged = false;
      startReader();
      state.notifyAll();
    }
    try {
      control(report);
      synchronized (state) {
        awaitState(() -> !jobAcknowledged && failure == null);
        checkOpen();
        pendingJob = null;
      }
    } catch (IOException failure) {
      terminate(failure);
      throw failure;
    }
  }

  /// Reports that a registered job no longer runs.
  public void jobEnded(String job, JsonObject record) throws IOException {
    control(Controls.jobEnded(job, record));
  }

  /// Releases the front's pending cleanup after the worker has removed the directory.
  public void jobDiscarded(String job) throws IOException {
    control(Controls.jobDiscarded(job));
  }

  /// Tells the front a compile of buffers at these versions started, of inputs it could not read.
  public void compileStarted(int run, Map<String, Integer> versions) throws IOException {
    control(Controls.started(run, versions), Interrupt.PRESERVE);
  }

  /// Tells the front a compile of buffers at these versions started, of inputs of this identity.
  public void compileStarted(int run, Map<String, Integer> versions, String identity)
      throws IOException {
    control(Controls.started(run, versions, identity), Interrupt.PRESERVE);
  }

  /// Tells the front the compile of this run ended.
  public void compileEnded(int run) throws IOException {
    control(Controls.ended(run), Interrupt.PRESERVE);
  }

  /// Tells the front the compile with this number was handed to the client.
  public void compiled(int compile) throws IOException {
    control(Controls.compiled(compile));
  }

  /// Tells the front a compile publishes some diagnostics of a path.
  public void published(String path) throws IOException {
    control(Controls.published(path));
  }

  /// Tells the front a compile publishes a syntax finding of a path.
  public void syntaxPublished(String path) throws IOException {
    control(Controls.syntaxPublished(path));
  }

  /// Tells the front a compile publishes no diagnostics of a path, which clears those before.
  public void cleared(String path) throws IOException {
    control(Controls.cleared(path));
  }

  /// Tells the front the compile with this number bound and retains this snapshot under this
  /// identity.
  public void bound(int compile, String snapshot, JsonObject retained) throws IOException {
    control(Controls.bound(compile, snapshot, retained));
  }

  /// Waits until the front has committed this complete checkpoint.
  public void prepareBound(int compile, String snapshot, JsonObject retained) throws IOException {
    var candidate = new Controls.BoundAck(compile, snapshot);
    synchronized (state) {
      checkOpen();
      if (pending != null) {
        throw new IOException("a bound checkpoint is already pending");
      }
      pending = candidate;
      acknowledged = false;
      startReader();
      state.notifyAll();
    }
    try {
      control(Controls.prepareBound(compile, snapshot, retained));
      synchronized (state) {
        awaitState(() -> !acknowledged && failure == null);
        checkOpen();
        pending = null;
      }
    } catch (IOException failure) {
      terminate(failure);
      throw failure;
    }
  }

  /// Reports a checkpoint encoding failure before a transfer starts.
  public void resourceFailed(int compile, String snapshot, Map<String, Integer> versions)
      throws IOException {
    control(Controls.resourceFailed(compile, snapshot, versions));
  }

  /// Ends the pipe and wakes all waiters.
  public void close() throws IOException {
    terminate(new IOException("child channel closed"));
  }

  /// Starts the sole pipe reader on first use.
  private void startReader() {
    if (!reading) {
      reading = true;
      Thread.ofPlatform().daemon().name("ae-child-input").start(this::readInputs);
    }
  }

  /// Reads controls independently of the session's delivery thread.
  private void readInputs() {
    try {
      while (true) {
        synchronized (state) {
          awaitState(() -> !readPermit && pending == null && pendingJob == null && failure == null);
          checkOpen();
        }
        Optional<Frames.Frame> frame = Frames.read(input, Long.MAX_VALUE, currentLength);
        if (frame.isEmpty()) {
          break;
        }
        receive(frame.orElseThrow());
      }
      terminate(new IOException("child input ended"), End.CLEAN);
    } catch (ControlTransfer.ScalarTooLarge failure) {
      try {
        control(Controls.inputResourceFailed());
        byte[] discard = new byte[8192];
        while (input.read(discard) != -1) {}
      } catch (IOException disconnected) {
        failure.addSuppressed(disconnected);
      }
      terminate(failure);
    } catch (IOException failure) {
      terminate(failure);
    }
  }

  /// Routes acknowledgments outside the bounded ordinary mailbox.
  private void receive(Frames.Frame frame) throws IOException {
    synchronized (state) {
      if (frame instanceof Frames.Control control) {
        Optional<Controls.JobAck> jobAck = Controls.jobAckValue(control.value());
        if (jobAck.isPresent()) {
          if (!jobAck.orElseThrow().equals(pendingJob) || jobAcknowledged) {
            throw new IOException("unexpected job acknowledgment");
          }
          jobAcknowledged = true;
          state.notifyAll();
          return;
        }
        Optional<Controls.BoundAck> ack = Controls.boundAck(control.value());
        if (ack.isPresent()) {
          if (!ack.orElseThrow().equals(pending) || acknowledged) {
            throw new IOException("unexpected bound acknowledgment");
          }
          acknowledged = true;
          state.notifyAll();
          return;
        }
      }
      Delivery delivery =
          switch (frame) {
            case Frames.Message message -> new Delivery.Message(message.body());
            case Frames.Control control -> Controls.delivery(control.value());
            case Frames.Oversized _ -> throw new IOException("oversized child input");
          };
      awaitState(() -> deliveries.size() == 2 && failure == null);
      checkOpen();
      deliveries.addLast(delivery);
      if (!(delivery instanceof Delivery.Retained) && !(delivery instanceof Delivery.Completed)) {
        readPermit = false;
      }
      state.notifyAll();
    }
  }

  /// Waits for a change to the state protected by its monitor.
  private void awaitState(BooleanSupplier waiting) throws IOException {
    awaitState(waiting, Interrupt.TERMINATE);
  }

  /// Lets even a superseded compile finish reporting its run without interrupting the shared pipe.
  private void awaitState(BooleanSupplier waiting, Interrupt interrupt) throws IOException {
    boolean interrupted = false;
    try {
      while (waiting.getAsBoolean()) {
        if (compileWriteWait != null && interrupt == Interrupt.PRESERVE) {
          compileWriteWait.accept(
              interrupted ? CompileWriteWait.AFTER_INTERRUPT : CompileWriteWait.INITIAL);
        }
        try {
          state.wait();
        } catch (InterruptedException cause) {
          interrupted = true;
          if (interrupt == Interrupt.TERMINATE) {
            throw new IOException("child channel interrupted", cause);
          }
        }
      }
    } finally {
      if (interrupted) Thread.currentThread().interrupt();
    }
  }

  /// Rejects work after the channel has ended.
  private void checkOpen() throws IOException {
    synchronized (state) {
      if (failure != null) {
        throw failure;
      }
    }
  }

  /// Marks the channel terminal before closing the output.
  private void terminate(IOException cause) {
    terminate(cause, End.FAILURE);
  }

  /// Records the terminal state before releasing blocked callers and closing the output.
  private void terminate(IOException cause, End ended) {
    synchronized (state) {
      if (failure != null) {
        return;
      }
      failure = cause;
      cleanEnd = ended == End.CLEAN;
      state.notifyAll();
    }
    Thread.ofPlatform()
        .daemon()
        .name("ae-child-close")
        .start(() -> {
          try {
            output.close();
          } catch (IOException ignored) {
            cause.addSuppressed(ignored);
          }
        });
    Thread.ofPlatform()
        .daemon()
        .name("ae-child-input-close")
        .start(() -> {
          try {
            input.close();
          } catch (IOException ignored) {
            cause.addSuppressed(ignored);
          }
        });
  }

  /// Tells the front an open or a change of a document was accepted, with its buffer, which holds
  /// its `path` and `version`.
  public void accepted(JsonObject buffer) throws IOException {
    control(Controls.buffer(buffer));
  }

  /// Tells the front the document at this path was closed.
  public void closed(String path) throws IOException {
    control(Controls.closed(path));
  }

  /// Tells the front a context was accepted.
  public void context(JsonObject context) throws IOException {
    control(Controls.context(context));
  }

  /// Tells the front the inputs are no longer of the blocked identity.
  public void unblocked() throws IOException {
    control(Controls.unblocked());
  }

  /// Tells the front the open documents wait for their text.
  public void resynchronizing() throws IOException {
    control(Controls.resynchronization(Controls.Waiting.YES));
  }

  /// Tells the front the open documents no longer wait for their text.
  public void resynchronized() throws IOException {
    control(Controls.resynchronization(Controls.Waiting.NO));
  }

  /// Reports that documents wait after taking an instruction to require fresh text.
  public void resynchronizationTakenWaiting() throws IOException {
    control(Controls.resynchronizationTaken(Controls.Waiting.YES));
  }

  /// Reports that no document waits after taking an instruction to require fresh text.
  public void resynchronizationTakenDone() throws IOException {
    control(Controls.resynchronizationTaken(Controls.Waiting.NO));
  }

  /// Writes one complete control and makes a failed write terminal.
  private void control(JsonObject value) throws IOException {
    control(value, Interrupt.TERMINATE);
  }

  /// Writes one complete control with the caller's wait policy.
  private void control(JsonObject value, Interrupt interrupt) throws IOException {
    acquireOutput(interrupt);
    try {
      controls.write(value);
      checkWriteCompleted();
    } catch (IOException cause) {
      terminate(cause);
      throw cause;
    } finally {
      releaseOutput();
    }
  }

  /// A clean end of input cannot invalidate a frame that has already been flushed.
  private void checkWriteCompleted() throws IOException {
    synchronized (state) {
      if (failure != null && !cleanEnd) {
        throw failure;
      }
    }
  }

  /// Serializes writes while allowing termination to wake writers waiting for their turn.
  private void acquireOutput(Interrupt interrupt) throws IOException {
    synchronized (state) {
      try {
        awaitState(() -> writing && failure == null, interrupt);
      } catch (IOException cause) {
        terminate(cause);
        throw cause;
      }
      checkOpen();
      writing = true;
    }
  }

  /// Gives the next writer a turn after a complete frame or failed write.
  private void releaseOutput() {
    synchronized (state) {
      writing = false;
      state.notifyAll();
    }
  }
}
