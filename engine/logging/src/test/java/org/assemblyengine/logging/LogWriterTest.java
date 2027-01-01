package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.event.Level;

/// Entries look the same everywhere, and an output that fails or hangs stays the writer's problem.
final class LogWriterTest {
  private static final Instant TIME = Instant.parse("2027-01-31T23:30:00.5Z");
  private static final String PROCESS = Long.toString(ProcessHandle.current().pid());

  @TempDir Path home;
  // Filled by the writer's thread. Waiting for the writer makes it visible to the test.
  private final StringBuilder written = new StringBuilder();
  private volatile boolean full;

  @Test
  void writesOneEntryWithItsFurtherLinesIndented() throws InterruptedException {
    LogWriter writer = started(this::append);
    log(writer, "read " + home + "\r\n2027-01-31 INFO faked\u001b[31m");

    assertEquals(
        "2027-01-31T23:30:00.500+00:00 INFO ["
            + PROCESS
            + " main] test: read ~\n    2027-01-31 INFO faked?[31m\n",
        written.toString());
  }

  @Test
  void doesNotTakeTheNameOfAClassForASecret() throws InterruptedException {
    LogWriter writer = started(this::append);
    writer.log(new LogLine(TIME, Level.INFO, "main", "org.x.TokenReader", "unexpected element"));
    writer.awaitWritten(Duration.ofSeconds(20));

    assertTrue(written.toString().endsWith("org.x.TokenReader: unexpected element\n"));
  }

  @Test
  void countsTheLinesThatCouldNotBeWritten() throws InterruptedException {
    LogWriter writer = started(this::append);
    full = true;
    log(writer, "lost");
    log(writer, "lost as well");
    full = false;
    log(writer, "kept");
    log(writer, "and the next");

    List<String> lines = written.toString().lines().toList();
    assertEquals(3, lines.size(), written.toString());
    assertTrue(lines.get(0).contains(" WARN "), lines.get(0));
    assertTrue(lines.get(0).contains("2 log entries are missing"), lines.get(0));
    assertTrue(lines.get(1).endsWith("kept"), lines.get(1));
    assertTrue(lines.get(2).endsWith("and the next"), lines.get(2));
  }

  @Test
  void usesTheDayOfTheUsersTimeZone() throws InterruptedException {
    var days = new StringBuilder();
    var writer = new LogWriter((day, _) -> days.append(day), home, ZoneId.of("Asia/Tokyo"));
    writer.start();
    log(writer, "late");

    assertEquals("2027-02-01", days.toString());
  }

  @Test
  void neverHoldsUpTheProgramWhenTheOutputHangs() {
    var never = new CountDownLatch(1);
    LogWriter writer = started((_, _) -> awaitForever(never));
    String text = "x".repeat(10_000);

    assertTimeoutPreemptively(
        Duration.ofSeconds(20),
        () -> {
          for (int line = 0; line < 2_000; line++) writer.log(line(text));
          writer.awaitWritten(Duration.ofMillis(50));
        });
  }

  @Test
  void endsQuietlyOnAFaultOfItsOwn() {
    LogWriter writer =
        started((_, _) -> {
          throw new IllegalStateException("a fault");
        });

    assertTimeoutPreemptively(
        Duration.ofSeconds(20),
        () -> {
          writer.log(line("one"));
          writer.awaitWritten(Duration.ofDays(1));
          writer.log(line("two"));
          writer.awaitWritten(Duration.ofDays(1));
        });
  }

  private LogWriter started(LogOutput output) {
    var writer = new LogWriter(output, home, ZoneOffset.UTC);
    writer.start();
    return writer;
  }

  private void append(LocalDate day, byte[] lines) throws IOException {
    if (full) throw new IOException("no space left on " + day);
    written.append(new String(lines, StandardCharsets.UTF_8));
  }

  private static void awaitForever(CountDownLatch never) throws IOException {
    try {
      never.await();
    } catch (InterruptedException interrupted) {
      throw new IOException(interrupted);
    }
  }

  private static void log(LogWriter writer, String text) throws InterruptedException {
    writer.log(line(text));
    writer.awaitWritten(Duration.ofSeconds(20));
  }

  private static LogLine line(String text) {
    return new LogLine(TIME, Level.INFO, "main", "test", text);
  }
}
