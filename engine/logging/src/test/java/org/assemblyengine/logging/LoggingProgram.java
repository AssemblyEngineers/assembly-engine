package org.assemblyengine.logging;

import java.nio.file.Path;
import java.time.InstantSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/// A small program that logs, for the tests that need a process of its own.
final class LoggingProgram {
  /// An object that cannot say what it is.
  private static final class Broken {
    @Override
    public String toString() {
      throw new IllegalStateException("no text");
    }
  }

  private LoggingProgram() {}

  /// Takes the log folder, what to do, and a name for its lines.
  public static void main(String[] arguments) throws InterruptedException {
    if (!arguments[0].equals("off")) {
      Logging.start(
          new LogSettings(
              Path.of(arguments[0]),
              "ae",
              Path.of(System.getProperty("user.home")),
              Level.INFO,
              InstantSource.system()));
    }
    Logger log = LoggerFactory.getLogger("program");

    switch (arguments[1]) {
      case "many" -> {
        for (int line = 0; line < 2_000; line++) log.info("{} {} end", arguments[2], line);
      }
      case "crash" -> {
        log.info("about to fail");
        Thread.currentThread()
            .setUncaughtExceptionHandler((_, thrown) -> {
              log.error("the program failed", thrown);
              System.exit(70);
            });
        throw new IllegalStateException("broken");
      }
      case "forever" -> {
        for (int line = 0; ; line++) {
          log.info("{} {} end", arguments[2], line);
          if (line == 1_000) System.out.println("running");
          if (line % 100 == 0) Thread.sleep(1);
        }
      }
      case "objects" -> {
        log.debug("detail");
        log.info("{} {} {}", new Broken(), new int[] {1, 2}, null);
        log.atWarn().addKeyValue("key", "value").log("with a key");
      }
      default -> throw new IllegalArgumentException(arguments[1]);
    }
    System.out.println("done");
    System.err.println("warned");
    System.exit(3);
  }
}
