package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

/// A full queue gives up the least important lines and says how many.
final class LogQueueTest {
  // Room for three lines of these tests and a bit.
  private final LogQueue queue = new LogQueue(700);

  @Test
  void keepsTheOrderAcrossLevels() throws InterruptedException {
    add(Level.INFO, "a");
    add(Level.ERROR, "b");
    add(Level.INFO, "c");

    assertEquals(new Taken(List.of("a", "b", "c"), 0), take());
  }

  @Test
  void dropsTheLeastImportantLinesFirst() throws InterruptedException {
    add(Level.WARN, "warning");
    add(Level.DEBUG, "detail");
    add(Level.INFO, "one");
    add(Level.INFO, "two");
    add(Level.ERROR, "error");

    assertEquals(new Taken(List.of("warning", "two", "error"), 2), take());
  }

  @Test
  void dropsANewLineWhenTheOthersMatterMore() throws InterruptedException {
    for (String text : List.of("a", "b", "c")) add(Level.WARN, text);
    add(Level.INFO, "d");

    assertEquals(new Taken(List.of("a", "b", "c"), 1), take());
    add(Level.INFO, "e");
    assertEquals(new Taken(List.of("e"), 0), take());
  }

  @Test
  void waitsOnlyAsLongAsItShould() {
    add(Level.INFO, "never written");
    assertTimeoutPreemptively(
        Duration.ofSeconds(5), () -> queue.awaitWritten(Duration.ofMillis(20)));
  }

  @Test
  void isDoneAtOnceWhenNothingWillWrite() {
    add(Level.INFO, "never written");
    queue.close();
    add(Level.INFO, "too late");
    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> queue.awaitWritten(Duration.ofDays(1)));
  }

  /// A batch with the texts of its lines only.
  private record Taken(List<String> texts, long dropped) {}

  private Taken take() throws InterruptedException {
    LogQueue.Batch batch = queue.take();
    queue.written();
    return new Taken(batch.lines().stream().map(LogLine::text).toList(), batch.dropped());
  }

  private void add(Level level, String text) {
    queue.add(new LogLine(Instant.EPOCH, level, "main", "test", text));
  }
}
