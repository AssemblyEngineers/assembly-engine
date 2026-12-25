package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.lsp.LspServer;
import org.assemblyengine.serve.ChildChannel;
import org.assemblyengine.serve.Worker;

/// A child of one hosted session, run on threads of the host. The front sees a process: two pipes,
/// an exit status and a way to end it.
final class HostedChild extends Process {
  // Java gives a process ended by SIGKILL this status.
  private static final int KILLED = 137;
  // A thread cannot be ended from outside, so a compile that ignores its closed pipe is left behind
  // after this long and only its result is lost.
  private static final long LEFT_BEHIND_AFTER_MILLIS = 2000;

  private final HostPipe toChild = new HostPipe();
  private final HostPipe toFront = new HostPipe();
  private final CountDownLatch exited = new CountDownLatch(1);
  private final AtomicBoolean said = new AtomicBoolean();
  private final Thread main;
  private volatile boolean destroyed;
  private volatile int status;

  /// What a child does with its channel until the front closes it, giving its exit status.
  @FunctionalInterface
  private interface Body {
    int run(ChildChannel channel) throws IOException;
  }

  private HostedChild(String name, PrintStream error, PrintStream prints, Body body) {
    main =
        Thread.ofPlatform()
            .daemon()
            .name("ae-host-" + name)
            .unstarted(() -> run(body, error, prints));
    main.start();
  }

  /// The compile child, which prints to the session's standard error.
  static HostedChild compile(PrintStream error) {
    return new HostedChild(
        "compile",
        error,
        error,
        channel -> LspServer.compile(new CompileRelay(channel), EditorInputs.NONE));
  }

  /// The worker, whose authoring code prints to the log of the job that runs.
  static HostedChild worker(Path site, PrintStream error) {
    var log = new WorkerLog(error);
    var prints = new PrintStream(log, true, StandardCharsets.UTF_8);
    return new HostedChild(
        "worker",
        error,
        prints,
        channel -> {
          var lists = new WorkerLists(site);
          var tools = new WorkerTools(site, lists);
          var authoring = Executors.newSingleThreadExecutor();
          try {
            return Worker.run(
                channel, lists, tools, new WorkerJobs(site, tools, authoring, log), authoring);
          } finally {
            authoring.shutdownNow();
          }
        });
  }

  private void run(Body body, PrintStream error, PrintStream prints) {
    int result = ExitCode.IO.status();
    EngineHost.enter(prints, this);
    try {
      var channel =
          new ChildChannel(
              new BufferedInputStream(toChild.input()), new BufferedOutputStream(toFront.output()));
      result = body.run(channel);
    } catch (IOException | RuntimeException failure) {
      say(failure, error);
    } catch (Error failure) {
      fault(failure, error);
    } finally {
      exit(destroyed ? KILLED : result);
    }
  }

  /// Ends this child as a process that halts for an error does, and leaves the host running.
  void fault(Throwable failure, PrintStream error) {
    say(failure, error);
    exit(ExitCode.ENGINE_FAULT.status());
  }

  /// Names the failure, once: the first one closes the pipes, and what fails for that is no news.
  private void say(Throwable failure, PrintStream error) {
    if (!destroyed && !said.getAndSet(true)) {
      error.print(Lines.fault(Faults.of(failure)) + "\n");
    }
  }

  private synchronized void exit(int with) {
    if (exited.getCount() == 0) return;
    status = with;
    toChild.closeReader();
    toFront.closeWriter();
    exited.countDown();
  }

  @Override
  public OutputStream getOutputStream() {
    return toChild.output();
  }

  @Override
  public InputStream getInputStream() {
    return toFront.input();
  }

  @Override
  public InputStream getErrorStream() {
    return InputStream.nullInputStream();
  }

  @Override
  public int waitFor() throws InterruptedException {
    exited.await();
    return status;
  }

  @Override
  public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
    return exited.await(timeout, unit);
  }

  @Override
  public int exitValue() {
    if (exited.getCount() > 0) throw new IllegalThreadStateException("process has not exited");
    return status;
  }

  @Override
  public void destroy() {
    synchronized (this) {
      if (destroyed || exited.getCount() == 0) return;
      destroyed = true;
    }
    toChild.closeWriter();
    toFront.closeReader();
    Thread.ofVirtual()
        .start(() -> {
          try {
            if (!exited.await(LEFT_BEHIND_AFTER_MILLIS, TimeUnit.MILLISECONDS)) {
              main.interrupt();
              exit(KILLED);
            }
          } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
          }
        });
  }

  @Override
  public Process destroyForcibly() {
    destroy();
    return this;
  }
}
