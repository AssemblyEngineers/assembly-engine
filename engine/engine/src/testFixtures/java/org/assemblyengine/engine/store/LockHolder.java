package org.assemblyengine.engine.store;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;

/// Another process that holds a lock on a file, or that looks whether any process holds one, for
/// tests of the store's locks. Only another process sees the operating system's locks as a prune
/// would: a second channel in the test's own process sees only the JVM's table of its locks, and on
/// some systems closing that channel drops the process's lock on the file.
public final class LockHolder implements AutoCloseable {
  private static final String HELD = "held";
  private static final String FREE = "free";
  private static final long WAIT_SECONDS = 30;

  private final Process process;

  private LockHolder(Process process) {
    this.process = process;
  }

  /// A process that holds a shared lock on the file, started once it holds it.
  public static LockHolder shared(Path file) throws IOException {
    return holding(file, "shared");
  }

  /// A process that holds an exclusive lock on the file, as a prune does, started once it holds it.
  public static LockHolder exclusive(Path file) throws IOException {
    return holding(file, "exclusive");
  }

  private static LockHolder holding(Path file, String mode) throws IOException {
    Process process = launch(file, mode);
    String said = firstLine(process);
    if (!said.equals(HELD)) {
      process.destroyForcibly();
      throw new IllegalStateException("the holder did not take its lock: " + said);
    }
    return new LockHolder(process);
  }

  /// Whether some process holds a lock on the file, shared or not: another process tries to take an
  /// exclusive lock on it without waiting, and releases it at once.
  public static boolean held(Path file) throws IOException, InterruptedException {
    return held(file, "probe");
  }

  /// Whether a lock excludes shared holders in another process.
  public static boolean exclusivelyHeld(Path file) throws IOException, InterruptedException {
    return held(file, "probe-shared");
  }

  /// Runs a nonblocking probe in a separate JVM so it can observe the operating system's lock.
  private static boolean held(Path file, String mode) throws IOException, InterruptedException {
    Process process = launch(file, mode);
    String said = firstLine(process);
    if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new IllegalStateException("the probe did not end");
    }

    return switch (said) {
      case HELD -> true;
      case FREE -> false;
      default -> throw new IllegalStateException("the probe said " + said);
    };
  }

  /// Ends the process, which releases its lock as it ends.
  public void release() throws IOException, InterruptedException {
    process.getOutputStream().close();
    if (!process.waitFor(WAIT_SECONDS, TimeUnit.SECONDS)) {
      throw new IllegalStateException("the holder did not end");
    }
  }

  /// Ends a process the test did not release, so that none outlives it.
  @Override
  public void close() {
    process.destroyForcibly();
  }

  private static Process launch(Path file, String mode) throws IOException {
    List<String> command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-cp",
            System.getProperty("java.class.path"),
            LockHolder.class.getName(),
            file.toString(),
            mode);
    return new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
  }

  private static String firstLine(Process process) throws IOException {
    var reader =
        new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
    String line = reader.readLine();
    return line == null ? "" : line;
  }

  /// The program of the other process. It holds a lock until its standard input ends or probes
  /// whether the requested lock can be taken.
  public static void main(String[] arguments) throws IOException {
    Path file = Path.of(arguments[0]);
    switch (arguments[1]) {
      case "probe" -> probe(file, StandardOpenOption.WRITE);
      case "probe-shared" -> probe(file, StandardOpenOption.READ);
      case "shared" -> holdShared(file);
      default -> holdExclusive(file);
    }
  }

  /// A failed nonblocking probe means another process holds an incompatible lock.
  private static void probe(Path file, StandardOpenOption access) throws IOException {
    boolean shared = access == StandardOpenOption.READ;
    try (var channel =
        shared
            ? FileChannel.open(file, StandardOpenOption.READ)
            : FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      FileLock taken = channel.tryLock(0, Long.MAX_VALUE, shared);
      say(taken == null ? HELD : FREE);
    }
  }

  // A shared lock needs only reading, so the holder can share a lock file it may not write.
  private static void holdShared(Path file) throws IOException {
    try (var channel = FileChannel.open(file, StandardOpenOption.READ);
        FileLock _ = channel.lock(0, Long.MAX_VALUE, true)) {
      holdUntilInputEnds();
    }
  }

  private static void holdExclusive(Path file) throws IOException {
    try (var channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE);
        FileLock _ = channel.lock()) {
      holdUntilInputEnds();
    }
  }

  private static void holdUntilInputEnds() throws IOException {
    say(HELD);
    System.in.transferTo(OutputStream.nullOutputStream());
  }

  private static void say(String line) {
    System.out.println(line);
    System.out.flush();
  }
}
