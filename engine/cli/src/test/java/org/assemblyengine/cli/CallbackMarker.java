package org.assemblyengine.cli;

import static java.nio.file.StandardWatchEventKinds.ENTRY_CREATE;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/// Observes the entry marker left by a fixture callback in an isolated site.
final class CallbackMarker {
  private static final int TIMEOUT_SECONDS = 30;
  private static final int STATE_CHECK_MILLIS = 50;

  private CallbackMarker() {}

  /// Stops waiting if the command finishes before its callback enters.
  static boolean await(Path marker, BooleanSupplier finished)
      throws IOException, InterruptedException {
    if (Files.exists(marker)) return true;
    Path directory = marker.getParent();
    try (var watcher = directory.getFileSystem().newWatchService()) {
      directory.register(watcher, ENTRY_CREATE);
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
      // Recheck disk after registration and on providers that deliver file events slowly.
      while (!Files.exists(marker)) {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0 || finished.getAsBoolean()) return Files.exists(marker);
        var key =
            watcher.poll(
                Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(STATE_CHECK_MILLIS)),
                TimeUnit.NANOSECONDS);
        if (key != null) {
          key.pollEvents();
          if (!key.reset())
            throw new IOException("Callback directory is no longer watched: " + directory);
        }
      }
      return true;
    }
  }
}
