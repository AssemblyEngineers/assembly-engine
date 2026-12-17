package org.assemblyengine.serve;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;

/// One child process of the front, from its start until the front ends it or it ends by itself.
///
/// Its pump reads what the child writes and hands each frame on at once, never waiting for the
/// client. What the front hands the child is written on a thread of its own, so neither the reader
/// nor a pump ever waits on a child that is slow to read.
final class Child {
  // How long the pump or feeder that saw the pipe end waits for the process to exit, so the account
  // of the end can give its status. Neither thread serves the session, and a child the front ended
  // itself is never waited for: nothing reports its end.
  private static final Duration EXIT_WAIT = Duration.ofSeconds(1);
  // Java gives a process ended by a signal the status 128 plus the signal's number, as a shell
  // does, so such a status is told with the signal it may stand for.
  private static final int SIGNALED = 128;
  private static final int LAST_SIGNAL = 64;

  /// Hears what a child writes and when it ends.
  interface Listener {
    /// The child wrote a frame.
    void received(Child child, Frames.Frame frame);

    /// The child's pipe ended, or failed with an error the front cannot read or write past. Its
    /// [Child#account()] says how.
    void ended(Child child);
  }

  private final Process process;
  private final OptionalLong pid;
  private final OutputStream input;
  private final ControlTransfer.Writer controls;
  private final ExecutorService feeder =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("ae-serve-feed").factory());
  // Set before the front destroys the process, so the end that follows is not waited for.
  private volatile boolean stopping;
  private volatile String account = "";

  /// A child over its started process, named by the process's id when it has one.
  private Child(Process process) {
    this.process = process;
    this.pid = pid(process);
    this.input = new BufferedOutputStream(process.getOutputStream());
    this.controls = new ControlTransfer.Writer(input);
  }

  /// Starts a child of the role and its pump, which reads message bodies up to `limit` bytes whole.
  static Child start(Launcher launcher, Launcher.Role role, long limit, Listener listener)
      throws IOException {
    var child = new Child(launcher.start(role));
    InputStream output = new BufferedInputStream(child.process.getInputStream());
    Thread.ofPlatform()
        .daemon()
        .name("ae-serve-pump")
        .start(() -> child.pump(output, limit, listener));
    return child;
  }

  /// Writes frames to the child, in order, on the child's own writing thread. A child whose input
  /// cannot be written is ended as one that ended by itself.
  void send(List<Outbound> frames, Listener listener) {
    feeder.execute(() -> {
      try {
        for (Outbound frame : frames) {
          switch (frame) {
            case Outbound.Message message -> Frames.writeMessage(input, message.body());
            case Outbound.Control control -> controls.write(control.value());
          }
        }
      } catch (IOException failure) {
        // A pipe that fails under a write belongs to a child that has ended or is ending.
        account = account("its input failed: " + failure.getMessage());
        end(listener);
      }
    });
  }

  /// Ends the child's process and stops writing to it.
  void end() {
    stopping = true;
    feeder.shutdownNow();
    process.destroyForcibly();
  }

  /// Completes only when the process has actually exited.
  CompletableFuture<Void> exited() {
    var exited = new CompletableFuture<Void>();
    Thread.ofPlatform()
        .daemon()
        .name("ae-serve-child-exit")
        .start(() -> {
          try {
            process.waitFor();
            exited.complete(null);
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            exited.completeExceptionally(new CompletionException(interrupted));
          }
        });
    return exited;
  }

  /// What names a child of the role in a line of the front's standard error, with its process id
  /// when it has one.
  String name(Launcher.Role role) {
    String named = role == Launcher.Role.COMPILE ? "compile process" : "worker process";
    return pid.isPresent() ? named + " " + pid.getAsLong() : named;
  }

  /// How the child's pipe ended, after its name in a line of the front's standard error: its exit
  /// status once known, and the failure if there was one. Empty for a child the front ended.
  String account() {
    return account;
  }

  /// Ends the child after a failure the front cannot write or read past, and tells the listener.
  private void end(Listener listener) {
    process.destroyForcibly();
    listener.ended(this);
  }

  /// How the pipe ended, with the exit status the child gave within the wait. `failure` names the
  /// failure that ended the pipe, null for a plain end of the child's output.
  private String account(@Nullable String failure) {
    if (stopping) return "";
    try {
      if (process.waitFor(EXIT_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        return "ended "
            + status(process.exitValue())
            + (failure == null ? "" : " after " + failure);
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    return "still ran "
        + EXIT_WAIT.toSeconds()
        + " second after "
        + (failure == null ? "its output ended" : failure);
  }

  /// A status, with the signal it stands for when it is one a signal gives.
  private static String status(int status) {
    if (status > SIGNALED && status <= SIGNALED + LAST_SIGNAL) {
      return "with status " + status + " (" + SIGNALED + " + signal " + (status - SIGNALED) + ")";
    }
    return "with status " + status;
  }

  /// The process id, or empty for a process that cannot give one.
  private static OptionalLong pid(Process process) {
    try {
      return OptionalLong.of(process.pid());
    } catch (UnsupportedOperationException _) {
      return OptionalLong.empty();
    }
  }

  /// Hands each frame on until the pipe ends or cannot be read, then reports the end once.
  private void pump(InputStream output, long limit, Listener listener) {
    try {
      for (Optional<Frames.Frame> frame = Frames.read(output, limit);
          frame.isPresent();
          frame = Frames.read(output, limit)) {
        listener.received(this, frame.orElseThrow());
      }
    } catch (IOException failure) {
      // A pipe that cannot be read past is the child's end, as the end of the pipe is.
      account = account("its output failed: " + failure.getMessage());
      end(listener);
      return;
    }
    account = account(null);
    listener.ended(this);
  }
}
