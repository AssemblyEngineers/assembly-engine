package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// Owns a server process and bounds its independent stdout and stderr readers.
public final class LspRuntimeProcess implements AutoCloseable {
  /// Whether a process must be observed for operation entries.
  enum Observation {
    DISABLED,
    REQUIRED,
    ISOLATED
  }

  private final Process process;
  private final ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();
  private final Future<String> stderr;
  private final Duration timeout;
  private final LspOperationObserver observer;

  /// Starts one process without merging its protocol and diagnostic streams.
  LspRuntimeProcess(List<String> command, Path directory, Duration timeout) throws IOException {
    this(command, directory, timeout, Observation.DISABLED);
  }

  /// Optionally observes the packaged process from before its main method starts.
  LspRuntimeProcess(List<String> command, Path directory, Duration timeout, Observation observation)
      throws IOException {
    this(command, directory, timeout, observation, null);
  }

  LspRuntimeProcess(
      List<String> command,
      Path directory,
      Duration timeout,
      Observation observation,
      LspOperationObserver.DescendantLaunch descendants)
      throws IOException {
    this(command, directory, timeout, observation, descendants, false);
  }

  LspRuntimeProcess(
      List<String> command,
      Path directory,
      Duration timeout,
      Observation observation,
      LspOperationObserver.DescendantLaunch descendants,
      boolean holdCompileChild)
      throws IOException {
    this.timeout = timeout;
    observer =
        observation != Observation.DISABLED
            ? new LspOperationObserver(
                command,
                directory,
                timeout,
                descendants,
                observation == Observation.ISOLATED && SessionEffects.observable(),
                observation == Observation.ISOLATED,
                holdCompileChild)
            : null;
    process =
        observation != Observation.DISABLED
            ? observer.process()
            : new ProcessBuilder(command).directory(directory.toFile()).start();
    stderr = readers.submit(() -> drain(process.getErrorStream()));
  }

  /// Starts the packaged serve front in a site with no stored inputs selected.
  public static LspRuntimeProcess serve(Path engine, Path site) throws IOException {
    var command = new ArrayList<>(LspRuntimeConformance.cli(engine));
    command.add("serve");
    return new LspRuntimeProcess(command, site, LspRuntimeConformance.TIMEOUT);
  }

  LspOperationObserver compileControl() throws IOException {
    if (observer == null) {
      throw new IOException("compiler control requires operation observation");
    }
    return observer;
  }

  /// Writes a turn's literal payloads together without waiting between its messages.
  public void sendAll(List<String> payloads) throws IOException, InterruptedException {
    var framed = new ByteArrayOutputStream();
    for (String payload : payloads) {
      byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
      byte[] header =
          ("Content-Length: " + bytes.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
      framed.write(header);
      framed.write(bytes);
    }
    await(
        readers.submit(() -> {
          process.getOutputStream().write(framed.toByteArray());
          process.getOutputStream().flush();
          return Boolean.TRUE;
        }));
  }

  /// Reads one framed body within the configured deadline.
  public Optional<String> read() throws IOException, InterruptedException {
    try {
      return await(readers.submit(() -> LspRuntimeFrames.read(process.getInputStream())));
    } catch (IOException failure) {
      if (observer != null) {
        observer.requireHealthy();
      }
      throw failure;
    }
  }

  /// The running front process, whose children a packaged lifecycle check observes.
  ProcessHandle handle() {
    return process.toHandle();
  }

  /// The completed process's diagnostic stream.
  String diagnostics() throws IOException, InterruptedException {
    if (process.isAlive()) {
      throw new IOException("diagnostics are complete only after the server exits");
    }
    return await(stderr);
  }

  /// Requires process termination with the expected status and no remaining stdout frame.
  public void requireExit(int expected) throws IOException, InterruptedException {
    process.getOutputStream().close();
    if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
      throw new IOException("server exit timed out");
    }
    String diagnostics = await(stderr);
    int actual = process.exitValue();
    if (actual != expected) {
      throw new IOException(
          "server exited " + actual + ", expected " + expected + "; stderr: " + diagnostics);
    }
    if (read().isPresent()) {
      throw new IOException("unexpected frame after last expected output; stderr: " + diagnostics);
    }
    if (observer != null) {
      List<String> entries = observer.entries();
      if (!entries.isEmpty()) {
        throw new IOException("server entered forbidden operations: " + entries);
      }
    }
  }

  /// Terminates only the process started by this instance and releases its readers.
  @Override
  public void close() throws IOException {
    process.destroyForcibly();
    boolean interrupted = Thread.interrupted();
    try {
      long deadline = System.nanoTime() + timeout.toNanos();
      while (process.isAlive()) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
          throw new IOException("server process could not be terminated");
        }
        try {
          process.waitFor(remaining, TimeUnit.NANOSECONDS);
        } catch (InterruptedException _) {
          interrupted = true;
        }
      }
      process.getInputStream().close();
      process.getOutputStream().close();
      process.getErrorStream().close();
    } finally {
      try {
        if (observer != null) {
          observer.close();
        }
      } finally {
        readers.shutdownNow();
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  /// Turns reader failures and deadline expiry into failures at the calling boundary.
  private <T> T await(Future<T> future) throws IOException, InterruptedException {
    try {
      return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException failure) {
      future.cancel(true);
      throw new IOException("server stream timed out", failure);
    } catch (ExecutionException failure) {
      throw new IOException("server stream failed", failure.getCause());
    }
  }

  /// Drains all diagnostics while retaining a bounded prefix for a failure report.
  private static String drain(InputStream stream) throws IOException {
    var captured = new ByteArrayOutputStream();
    byte[] buffer = new byte[4096];
    int count;
    while ((count = stream.read(buffer)) >= 0) {
      int retained = Math.min(count, 65536 - captured.size());
      captured.write(buffer, 0, retained);
    }
    return captured.toString(StandardCharsets.UTF_8);
  }
}
