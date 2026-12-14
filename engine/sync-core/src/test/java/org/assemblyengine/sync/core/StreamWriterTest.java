package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Pins how lines reach a connection: one line at a time and the next only after the one before is
/// whole, a large line in slices, and the three ways a connection stops taking them: the client
/// closes it, it takes no byte for the timeout, or the server stops while the writer waits. The
/// connection is a stream the test controls, so a client that stops reading is a write that blocks.
class StreamWriterTest {
  private static final int SLICE = 64 * 1024;
  private static final StreamTimings QUICK =
      new StreamTimings(Duration.ofMillis(300), Duration.ofMillis(20));
  // For a test whose trace must hold no stall: a look returns as soon as its write is done, so the
  // long wait costs nothing, and a busy machine cannot make a slow write look like a stall.
  private static final StreamTimings PATIENT =
      new StreamTimings(Duration.ofMinutes(1), Duration.ofSeconds(10));

  private ExecutorService writers;

  @BeforeEach
  void startWriters() {
    writers = Executors.newCachedThreadPool();
  }

  @AfterEach
  void stopWriters() {
    writers.shutdownNow();
  }

  /// Lines to give, counting how many were asked for.
  private static final class Lines implements FrameSource {
    private final Iterator<Line> lines;
    final AtomicInteger asked = new AtomicInteger();

    Lines(Line... lines) {
      this.lines = List.of(lines).iterator();
    }

    @Override
    public Optional<Line> next() {
      asked.incrementAndGet();
      return lines.hasNext() ? Optional.of(lines.next()) : Optional.empty();
    }
  }

  private static FrameSource.Line line(String text, String written) {
    return new FrameSource.Line(text, written);
  }

  /// A connection that takes bytes until the test blocks it, and records the steps.
  private static final class Connection extends OutputStream {
    final ByteArrayOutputStream taken = new ByteArrayOutputStream();
    final CountDownLatch blocked = new CountDownLatch(1);
    final CountDownLatch interrupted = new CountDownLatch(1);
    // What a blocked write waits on: a latch nobody opens, unless the test sets one to open.
    volatile CountDownLatch release = new CountDownLatch(1);
    volatile boolean blocking;
    volatile boolean closed;
    volatile long delayMillis;

    @Override
    public void write(int b) throws IOException {
      write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public void write(byte[] bytes, int from, int length) throws IOException {
      if (closed) {
        throw new IOException("the client closed the connection");
      }
      if (blocking) {
        blocked.countDown();
        try {
          release.await();
        } catch (InterruptedException e) {
          interrupted.countDown();
          Thread.currentThread().interrupt();
          throw new IOException("the write was interrupted", e);
        }
      }
      if (delayMillis > 0) {
        // A client that reads slowly takes time for every 64 KiB it is given, so one write of
        // the whole line waits as long as the slices of it do together.
        long slices = ((long) length + SLICE - 1) / SLICE;
        try {
          Thread.sleep(delayMillis * slices);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("the write was interrupted", e);
        }
      }
      taken.write(bytes, from, length);
    }
  }

  private StreamWriter writerOver(
      Connection connection, StreamTimings timings, AtomicBoolean stopping, List<String> trace) {
    return new StreamWriter(connection, writers, timings, stopping::get, trace::add);
  }

  @Test
  void linesAreWrittenInOrderAndEachIsTracedOnceItIsWhole() {
    var connection = new Connection();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("two\n", "write 2"), line("end\n", "end"));

    writerOver(connection, PATIENT, new AtomicBoolean(), trace).run(lines);

    assertEquals("one\ntwo\nend\n", connection.taken.toString(StandardCharsets.UTF_8));
    assertEquals(List.of("status 200", "write 1", "write 2", "end"), trace);
    assertEquals(4, lines.asked.get(), "three lines and the question that found there are no more");
  }

  @Test
  void aLineIsAskedForOnlyWhenTheOneBeforeIsWholeOnTheConnection() throws Exception {
    var connection = new Connection();
    connection.blocking = true;
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("two\n", "write 2"));
    var finished = new CountDownLatch(1);
    writers.execute(() -> {
      writerOver(connection, PATIENT, new AtomicBoolean(), trace).run(lines);
      finished.countDown();
    });

    assertTrue(connection.blocked.await(5, TimeUnit.SECONDS));

    // The first line is held by the connection, so the second has not been asked for. No look
    // comes while the test reads the trace, so it holds no stall.
    assertEquals(1, lines.asked.get());
    assertEquals(List.of("status 200"), trace);
    // The writer ends when its threads are interrupted, as they are when the server stops.
    writers.shutdownNow();
    assertTrue(finished.await(5, TimeUnit.SECONDS));
  }

  @Test
  void aLineLargerThanASliceIsWrittenWholeAndInOrder() {
    var connection = new Connection();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    String big = "x".repeat(200_000) + "y\n";
    var lines = new Lines(line(big, "write 1"));

    writerOver(connection, PATIENT, new AtomicBoolean(), trace).run(lines);

    assertArrayEquals(big.getBytes(StandardCharsets.UTF_8), connection.taken.toByteArray());
    assertEquals(List.of("status 200", "write 1"), trace);
  }

  @Test
  void aConnectionThatTakesEachSliceInTimeIsNeverGivenUpOnHoweverLongTheLineTakesInAll() {
    var connection = new Connection();
    connection.delayMillis = 120;
    var trace = Collections.synchronizedList(new ArrayList<String>());
    String big = "x".repeat(200_000) + "y\n";
    var lines = new Lines(line(big, "write 1"));

    writerOver(connection, QUICK, new AtomicBoolean(), trace).run(lines);

    // Four slices of 120 ms are 480 ms, more than the timeout of 300 ms, and no slice waited for
    // it. A line written in one piece would wait for all four at once and be given up on.
    assertEquals(big.length(), connection.taken.size());
    assertEquals("write 1", trace.get(trace.size() - 1));
    assertTrue(!trace.contains("timed out"), trace.toString());
  }

  @Test
  void aClientThatClosedTheConnectionEndsTheStreamAndNothingMoreIsAskedFor() {
    var connection = new Connection();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("two\n", "write 2"), line("end\n", "end"));
    connection.closed = true;

    writerOver(connection, PATIENT, new AtomicBoolean(), trace).run(lines);

    assertEquals(List.of("status 200", "closed"), trace);
    assertEquals(1, lines.asked.get());
    assertEquals(0, connection.taken.size());
  }

  @Test
  void aConnectionThatTakesNoByteForTheTimeoutIsClosedWithNothingMoreWritten() throws Exception {
    var connection = new Connection();
    connection.blocking = true;
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("end\n", "end"));

    writerOver(connection, QUICK, new AtomicBoolean(), trace).run(lines);

    assertEquals(List.of("status 200", "stalled", "timed out"), trace);
    assertEquals(1, lines.asked.get(), "no other line was asked for, the end frame included");
    assertTrue(
        connection.interrupted.await(5, TimeUnit.SECONDS),
        "the blocked write was interrupted, which closes the channel it waits on");
  }

  @Test
  void aServerThatStopsWhileTheWriterWaitsClosesTheConnectionWithNothingMoreWritten()
      throws Exception {
    var connection = new Connection();
    connection.blocking = true;
    var stopping = new AtomicBoolean();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("end\n", "end"));
    var slow = new StreamTimings(Duration.ofSeconds(30), Duration.ofMillis(20));
    writers.execute(() -> {
      try {
        connection.blocked.await();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      stopping.set(true);
    });

    writerOver(connection, slow, stopping, trace).run(lines);

    assertEquals(List.of("status 200", "stalled", "server stopped"), trace);
    assertEquals(1, lines.asked.get());
    assertTrue(connection.interrupted.await(5, TimeUnit.SECONDS));
  }

  @Test
  void aThreadTheServerInterruptsWhileItWaitsClosesTheConnectionAsAStoppedServerDoes()
      throws Exception {
    var connection = new Connection();
    connection.blocking = true;
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"), line("end\n", "end"));
    var slow = new StreamTimings(Duration.ofSeconds(30), Duration.ofMillis(20));
    var serving = new AtomicReference<Thread>();
    var done = new CountDownLatch(1);
    writers.execute(() -> {
      serving.set(Thread.currentThread());
      writerOver(connection, slow, new AtomicBoolean(), trace).run(lines);
      done.countDown();
    });
    assertTrue(connection.blocked.await(5, TimeUnit.SECONDS));
    for (int i = 0; i < 1000 && !trace.contains("stalled"); i++) {
      Thread.sleep(5);
    }
    assertTrue(trace.contains("stalled"), trace.toString());

    serving.get().interrupt();

    assertTrue(done.await(5, TimeUnit.SECONDS));
    assertEquals(List.of("status 200", "stalled", "server stopped"), trace);
    assertEquals(1, lines.asked.get());
    assertTrue(connection.interrupted.await(5, TimeUnit.SECONDS));
  }

  @Test
  void aServerThatAlreadyStoppedDoesNotMakeAConnectionThatTakesBytesWait() {
    var connection = new Connection();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("end\n", "end"));

    writerOver(connection, PATIENT, new AtomicBoolean(true), trace).run(lines);

    assertEquals("end\n", connection.taken.toString(StandardCharsets.UTF_8));
    assertEquals(List.of("status 200", "end"), trace);
  }

  @Test
  void aWriterThatCanNoLongerRunAWriteIsAServerThatStopped() {
    var connection = new Connection();
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"));
    writers.shutdownNow();

    writerOver(connection, QUICK, new AtomicBoolean(), trace).run(lines);

    assertEquals(List.of("status 200", "server stopped"), trace);
  }

  @Test
  void aStallThatClearsBeforeTheTimeoutIsTracedAndTheLineIsWritten() throws Exception {
    var connection = new Connection();
    connection.blocking = true;
    var trace = Collections.synchronizedList(new ArrayList<String>());
    var lines = new Lines(line("one\n", "write 1"));
    var finished = new CountDownLatch(1);
    var slow = new StreamTimings(Duration.ofSeconds(30), Duration.ofMillis(20));
    writers.execute(() -> {
      writerOver(connection, slow, new AtomicBoolean(), trace).run(lines);
      finished.countDown();
    });
    // The write is held until the test opens it, so it is stalled for a look to see, and clears
    // long before the timeout.
    for (int i = 0; i < 1000 && !trace.contains("stalled"); i++) {
      Thread.sleep(5);
    }
    assertTrue(trace.contains("stalled"), trace.toString());

    connection.release.countDown();

    assertTrue(finished.await(5, TimeUnit.SECONDS));
    assertEquals(List.of("status 200", "stalled", "write 1"), trace);
    assertEquals("one\n", connection.taken.toString(StandardCharsets.UTF_8));
  }
}
