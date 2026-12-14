package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/// Waits for file checkpoints published by fixture processes.
final class FixtureCheckpoints {
  private static final long STATE_CHECK_NANOS = TimeUnit.MILLISECONDS.toNanos(100);

  private FixtureCheckpoints() {}

  static Optional<Path> await(
      Path directory, Duration timeout, BooleanSupplier ended, String... names)
      throws IOException, InterruptedException {
    long deadline = System.nanoTime() + timeout.toNanos();
    try (var watcher = directory.getFileSystem().newWatchService()) {
      directory.register(watcher, StandardWatchEventKinds.ENTRY_CREATE);
      while (true) {
        boolean finished = ended.getAsBoolean();
        // Test the paths after registration and after checking exit. The child may have already
        // published a checkpoint, including immediately before exiting.
        for (String name : names) {
          Path marker = directory.resolve(name);
          if (Files.exists(marker)) return Optional.of(marker);
        }
        long remaining = deadline - System.nanoTime();
        if (finished || remaining <= 0) return Optional.empty();

        // Process completion does not signal the watcher, and some providers batch events.
        var key = watcher.poll(Math.min(remaining, STATE_CHECK_NANOS), TimeUnit.NANOSECONDS);
        if (key != null) {
          key.pollEvents();
          if (!key.reset())
            throw new IOException("checkpoint directory became unavailable: " + directory);
        }
      }
    }
  }
}
