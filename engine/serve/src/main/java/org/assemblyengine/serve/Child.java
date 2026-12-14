package org.assemblyengine.serve;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/// One child process of the front, from its start until the front ends it or it ends by itself.
///
/// Its pump reads what the child writes and hands each frame on at once, never waiting for the
/// client. What the front hands the child is written on a thread of its own, so neither the reader
/// nor a pump ever waits on a child that is slow to read.
final class Child {
  /// Hears what a child writes and when it ends.
  interface Listener {
    /// The child wrote a frame.
    void received(Child child, Frames.Frame frame);

    /// The child's pipe ended, or failed with an error the front cannot read past.
    void ended(Child child);
  }

  private final Process process;
  private final OutputStream input;
  private final ControlTransfer.Writer controls;
  private final ExecutorService feeder =
      Executors.newSingleThreadExecutor(
          Thread.ofPlatform().daemon().name("ae-serve-feed").factory());

  private Child(Process process) {
    this.process = process;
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
      } catch (IOException _) {
        // A pipe that fails under a write belongs to a child that has ended or is ending.
        end(listener);
      }
    });
  }

  /// Ends the child's process and stops writing to it.
  void end() {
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

  /// Ends the child after a failure the front cannot write past, and tells the listener.
  private void end(Listener listener) {
    process.destroyForcibly();
    listener.ended(this);
  }

  /// Hands each frame on until the pipe ends or cannot be read, then reports the end once.
  private void pump(InputStream output, long limit, Listener listener) {
    try {
      for (Optional<Frames.Frame> frame = Frames.read(output, limit);
          frame.isPresent();
          frame = Frames.read(output, limit)) {
        listener.received(this, frame.orElseThrow());
      }
    } catch (IOException _) {
      // A pipe that cannot be read past is the child's end, as the end of the pipe is.
      end(listener);
      return;
    }
    listener.ended(this);
  }
}
