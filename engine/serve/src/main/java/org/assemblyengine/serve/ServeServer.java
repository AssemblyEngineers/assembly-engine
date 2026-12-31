package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.workspace.KeptErrors;
import org.assemblyengine.workspace.MessageBound;
import org.jspecify.annotations.Nullable;

/// Serves one `ae serve` session on standard input and output: the front process, which reads the
/// client, relays to the compile process and the worker, and writes the client.
public final class ServeServer {
  /// The most message body the compile queue or the worker queue holds, and the most a client that
  /// has stopped reading may leave unread: 64 MiB.
  static final long BOUND = MessageBound.BYTES;

  private ServeServer() {}

  /// The streams of the session: the client's input and output, and standard error.
  public record Streams(InputStream input, OutputStream output, PrintStream error) {}

  /// Serves the session until `exit`, the end of the client's input, or a client that stopped
  /// reading, and returns the status to exit with. A pipe of the front that fails ends the session
  /// with an [IOException].
  public static int run(Streams streams, ClientProtocol protocol, Launcher launcher)
      throws IOException {
    return run(streams, protocol, launcher, BOUND);
  }

  /// Serves a session with its job ledger held across worker replacements.
  public static int run(Streams streams, ClientProtocol protocol, Launcher launcher, Path site)
      throws IOException {
    try (var ledger = JobLedger.open(site)) {
      Engine.recoverScene(site);
      return run(streams, protocol, launcher, BOUND, ledger, null);
    }
  }

  /// Serves a selected world after the client's initialization agrees with its inspection.
  public static int runWorld(
      Streams streams, ClientProtocol protocol, Launcher launcher, WorldLayout world)
      throws IOException {
    return run(streams, protocol, launcher, BOUND, null, new ClientHandshake(world));
  }

  /// Serves a session whose queues hold at most `bound` bytes of message body.
  static int run(Streams streams, ClientProtocol protocol, Launcher launcher, long bound)
      throws IOException {
    @Nullable JobLedger noJobLedger = null;
    return run(streams, protocol, launcher, bound, noJobLedger, null);
  }

  /// Serves a session with an optional job ledger for its entire lifetime.
  private static int run(
      Streams streams,
      ClientProtocol protocol,
      Launcher launcher,
      long bound,
      @Nullable JobLedger ledger,
      @Nullable ClientHandshake handshake)
      throws IOException {
    ScheduledExecutorService scheduler =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("ae-serve-timer").factory());
    try {
      return run(streams, protocol, launcher, bound, ledger, Timers.on(scheduler), handshake);
    } finally {
      scheduler.shutdownNow();
    }
  }

  /// Serves a site using a caller-owned timer.
  static int run(
      Streams streams, ClientProtocol protocol, Launcher launcher, Path site, Timers timers)
      throws IOException {
    try (var ledger = JobLedger.open(site)) {
      Engine.recoverScene(site);
      return run(streams, protocol, launcher, BOUND, ledger, timers, null);
    }
  }

  /// Serves a selected world using a caller-owned timer and the same initialization checks.
  static int runWorld(
      Streams streams, ClientProtocol protocol, Launcher launcher, Path root, Timers timers)
      throws IOException {
    var world = WorldLayout.open(root);
    return run(streams, protocol, launcher, BOUND, null, timers, new ClientHandshake(world));
  }

  /// Routes a session using the supplied timers.
  private static int run(
      Streams streams,
      ClientProtocol protocol,
      Launcher launcher,
      long bound,
      @Nullable JobLedger ledger,
      Timers timers,
      @Nullable ClientHandshake handshake)
      throws IOException {
    KeptErrors.load();
    var queue = new ClientQueue();
    var router = new Router(protocol, launcher, timers, queue, streams.error(), bound, ledger);
    try {
      if (handshake == null) router.start();
      else router.expectHandshake(handshake);
      daemon("ae-serve-writer", new ClientWriter(queue, protocol, streams.output(), router));
      daemon("ae-serve-reader", () -> read(streams.input(), protocol, router));

      Router.End end = await(router);
      if (end.drain() == Router.Drain.WRITE) {
        queue.close();
        queue.drained();
      }
      return end.status();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("the session was interrupted");
    } catch (Error error) {
      // Before the children are waited for, which could hold the process up.
      KeptErrors.raise(error);
      throw error;
    } finally {
      try {
        finish(router);
      } finally {
        router.closeClientLedger();
      }
    }
  }

  /// Ends both children before releasing session-owned files.
  private static void finish(Router router) throws IOException {
    try {
      router.finishAsync().join();
    } catch (CompletionException failure) {
      throw new IOException("a child could not be ended", failure.getCause());
    }
  }

  /// Hands each message the client sends to the front until the client's input ends.
  private static void read(InputStream input, ClientProtocol protocol, Router router) {
    try {
      for (Optional<byte[]> frame = protocol.read(input);
          frame.isPresent();
          frame = protocol.read(input)) {
        router.fromClient(frame.orElseThrow());
      }
      router.clientEnded();
    } catch (IOException failure) {
      router.failed(failure);
    }
  }

  /// Waits for the session to end, rethrowing the failure of a pipe that ended it.
  private static Router.End await(Router router) throws IOException, InterruptedException {
    try {
      return router.end().get();
    } catch (ExecutionException failure) {
      if (failure.getCause() instanceof IOException io) {
        throw io;
      }
      throw new IllegalStateException("the session ended with an engine fault", failure.getCause());
    }
  }

  private static void daemon(String name, Runnable body) {
    Thread.ofPlatform().daemon().name(name).start(body);
  }
}
