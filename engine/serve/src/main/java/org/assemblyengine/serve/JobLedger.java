package org.assemblyengine.serve;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.Set;

/// The job directories owned by one serve session, including across worker replacements.
public final class JobLedger implements AutoCloseable {
  private final Path jobs;
  private final Path file;
  private final long number;
  private final FileChannel channel;
  private final FileLock lock;
  private final Set<String> registered = new LinkedHashSet<>();
  private boolean retained;

  /// Holds the session's new file and lock until cleanup.
  private JobLedger(Path jobs, Path file, long number, FileChannel channel, FileLock lock) {
    this.jobs = jobs;
    this.file = file;
    this.number = number;
    this.channel = channel;
    this.lock = lock;
  }

  /// Creates a fresh ledger without taking over an abandoned session's file.
  public static JobLedger open(Path site) throws IOException {
    Path jobs = site.resolve(".ae/jobs");
    Files.createDirectories(jobs);
    for (long number = 1; number > 0; number++) {
      Path file = jobs.resolve("serve-" + number);
      FileChannel channel;
      try {
        channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      } catch (FileAlreadyExistsException occupied) {
        continue;
      }
      try {
        FileLock lock = channel.lock();
        return new JobLedger(jobs, file, number, channel, lock);
      } catch (IOException failure) {
        channel.close();
        Files.deleteIfExists(file);
        throw failure;
      }
    }
    throw new IOException("serve session numbers exhausted");
  }

  /// The number reserved for this ownership file.
  public long number() {
    return number;
  }

  /// Records the id before the worker is permitted to create its directory.
  public synchronized void register(String id) throws IOException {
    if (!id.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("invalid job id");
    if (registered.contains(id)) return;
    ByteBuffer bytes = StandardCharsets.UTF_8.encode(id + "\n");
    while (bytes.hasRemaining()) channel.write(bytes);
    registered.add(id);
  }

  /// Removes a registered job directory without changing the recovery ledger.
  public synchronized void remove(String id) throws IOException {
    if (!registered.contains(id)) throw new IllegalArgumentException("unknown job id");
    Path directory = jobs.resolve(id);
    if (!Files.exists(directory)) return;
    try (var paths = Files.walk(directory)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }

  /// Retains completed jobs and their ownership file when this owner closes.
  public synchronized void retain() {
    retained = true;
  }

  @Override
  public synchronized void close() throws IOException {
    try {
      if (!retained) {
        for (String id : registered) remove(id);
        Files.delete(file);
      }
    } finally {
      try {
        lock.release();
      } finally {
        channel.close();
      }
    }
  }
}
