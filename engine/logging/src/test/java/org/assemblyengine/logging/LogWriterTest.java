package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
  void leavesOutTheMiddleOfALongEntry() throws InterruptedException {
    log(started(this::append), "first\n" + "a frame\n".repeat(10_000) + "last");

    String entry = written.toString();
    assertTrue(entry.contains("first\n"), entry);
    assertTrue(entry.contains("\n    (some of this entry was left out here)\n    a frame"), entry);
    assertTrue(entry.endsWith("    last\n"), entry);
    assertTrue(entry.length() < 60_000, () -> "length " + entry.length());
  }

  @Test
  void masksASecretWhoseNameIsLeftOut() throws InterruptedException {
    // The name ends just before the part of the end that is kept, and the key starts that part.
    String end = "\n" + "b".repeat(7_980);
    log(started(this::append), "a\n".repeat(20_000) + "serverKey:\n\"made-up-word\"" + end);

    assertTrue(written.toString().endsWith(end.replace("\n", "\n    ") + "\n"));
    assertFalse(written.toString().contains("made-up-word"));
  }

  @Test
  void masksAServerWhosePortIsLeftOut() throws InterruptedException {
    String server = "host.example:2556";
    String start = "a".repeat(23_987) + " ";
    log(started(this::append), start + server + "\nb".repeat(20_000));

    assertTrue(written.toString().contains("a [server]"));
    assertFalse(written.toString().contains("host.example"));
  }

  @Test
  void leavesOutTheEndOfATextThatIsTooLongToMask() throws InterruptedException {
    // The limit divides the name of the server from its port. Masking the token leaves so little
    // that the name would stand in the part of the start that is kept.
    String start = "first\n" + "a\n".repeat(1_000) + "token: ";
    String server = "\nhost.example";
    String token = "x".repeat(LogLine.LONGEST_TEXT - start.length() - server.length());
    log(started(this::append), start + token + server + ":2556 and more");

    assertTrue(written.toString().contains("test: first\n"));
    assertTrue(written.toString().endsWith("(some of this entry was left out here)\n"));
    assertFalse(written.toString().contains("host.example"));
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
