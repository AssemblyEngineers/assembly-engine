package org.assemblyengine.cli;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/// Processes that end in an error, each in a state that no command line reaches in the same way
/// every time.
public final class FailingChild {
  /// The file the shutdown hook of [#main] writes in the process's directory.
  static final String HOOK_RAN = "hook-ran";

  private FailingChild() {}

  /// Runs `standalone`, the child of one solve with a shutdown hook as a solver's library may
  /// register and a thread of the solver that fails, or `full-error`, a session that fails once
  /// nothing more fits in its standard error, which nobody reads.
  public static void main(String[] arguments) throws InterruptedException {
    switch (arguments[0]) {
      case "standalone" -> solve();
      case "full-error" -> failWithStandardErrorFull();
      default -> throw new IllegalArgumentException(arguments[0]);
    }
  }

  private static void solve() {
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              try {
                Files.writeString(Path.of(HOOK_RAN), "");
              } catch (IOException failure) {
                throw new IllegalStateException(failure);
              }
            }));
    Thread.ofPlatform()
        .daemon()
        .start(() -> {
          try {
            while (Thread.getDefaultUncaughtExceptionHandler() == null) {
              Thread.sleep(Duration.ofMillis(10));
            }
            Thread.sleep(Duration.ofMillis(500));
          } catch (InterruptedException _) {
            return;
          }
          throw new AssertionError("a thread of the solver");
        });
    ServeChild.main(new String[] {"standalone"});
  }

  private static void failWithStandardErrorFull() throws InterruptedException {
    var err = new PrintStream(System.err, false, StandardCharsets.UTF_8);
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(err));
    UncaughtFaults.serveASession();
    // More than a pipe holds, so this thread stays in its write.
    Thread.ofPlatform()
        .daemon()
        .start(() -> {
          try (var full = new FileOutputStream(FileDescriptor.err)) {
            full.write(new byte[8 << 20]);
          } catch (IOException failure) {
            throw new IllegalStateException(failure);
          }
        });
    Thread.sleep(Duration.ofSeconds(1));
    throw new AssertionError("an error that nothing can report");
  }
}
