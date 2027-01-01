package org.assemblyengine.logging;

import java.nio.file.Path;
import java.time.Duration;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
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
    if (!arguments[0].equals("off")) startLogging(arguments[0]);
    if (arguments[1].equals("threads")) logFromNewThreads();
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
          if (line % 100 == 0) Thread.sleep(1);
        }
      }
      case "waiting" -> {
        for (int line = 0; line < 2_000; line++) log.info("{} {} end", arguments[2], line);
        System.out.println("waiting");
        Thread.sleep(Duration.ofDays(1));
      }
      case "halt" -> {
        for (int line = 0; line < 2_000; line++) log.info("{} {} end", arguments[2], line);
        Logging.writeOut();
        Runtime.getRuntime().halt(5);
      }
      case "objects" -> {
        log.debug("detail");
        log.info("{} {} {}", new Broken(), new int[] {1, 2}, null);
        log.atWarn()
            .addKeyValue("a", "{}")
            .addKeyValue("b", new Broken())
            .addKeyValue("key", "live")
            .log("with {}", "keys");
      }
      case "builder" ->
          log.atError().log("cannot read {}", "a.ae", new IllegalStateException("broken"));
      case "late" ->
          Runtime.getRuntime().addShutdownHook(new Thread(() -> startLogging(arguments[2])));
      case "threads" -> log.info("main");
      default -> throw new IllegalArgumentException(arguments[1]);
    }
    System.out.println("done");
    System.err.println("warned");
    System.exit(3);
  }

  private static void startLogging(String folder) {
    Path home = Path.of(System.getProperty("user.home"));
    Logging.start(new LogSettings(Path.of(folder), "ae", home, Level.INFO, InstantSource.system()));
  }

  /// Logs from eight threads that ask for the first loggers of the program at the same moment.
  private static void logFromNewThreads() throws InterruptedException {
    var together = new CountDownLatch(8);
    var threads = new ArrayList<Thread>();
    for (int number = 0; number < 8; number++) {
      String name = "thread-" + number;
      threads.add(
          Thread.ofPlatform()
              .start(() -> {
                together.countDown();
                while (together.getCount() > 0) Thread.onSpinWait();
                LoggerFactory.getLogger(name).info("first");
              }));
    }
    for (Thread thread : threads) thread.join();
  }
}
