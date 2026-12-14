package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the journal: JSON lines appended by one writer thread, a confirmation only once the flush
/// returned, and a last line that a crash cut short ignored.
class JournalTest {
  @TempDir Path directory;

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static <T> T await(CompletableFuture<T> future) throws Exception {
    return future.get(10, TimeUnit.SECONDS);
  }

  @Test
  void aLineIsConfirmedWithTheOffsetItBeginsAtAndIsReadBack() throws Exception {
    try (var journal = Journal.open(directory, Journal::force)) {
      long first = await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      long second = await(journal.append("a.jsonl", bytes("{\"n\":22}")));

      List<Journal.Span> spans = journal.scan("a.jsonl");

      assertEquals(0, first);
      assertEquals("{\"n\":1}\n".length(), second);
      assertEquals(List.of(new Journal.Span(0, 7), new Journal.Span(8, 8)), spans);
      assertArrayEquals(bytes("{\"n\":22}"), journal.read("a.jsonl", spans.get(1)));
    }
  }

  @Test
  void aLineIsNotConfirmedUntilItsFlushReturns() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      gate.holdNext();

      CompletableFuture<Long> line = journal.append("a.jsonl", bytes("{}"));
      gate.awaitHeld();

      assertFalse(line.isDone());
      assertEquals("{}\n", Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));

      gate.release();

      assertEquals(0, await(line));
    }
  }

  @Test
  void aFailedFlushFailsTheConfirmationAndCutsTheLineOffSoTheNextOneTakesItsPlace()
      throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      gate.failNext();

      CompletableFuture<Long> failed = journal.append("a.jsonl", bytes("{}"));
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("[]"));

      ExecutionException thrown = assertThrows(ExecutionException.class, () -> await(failed));
      assertTrue(thrown.getCause() instanceof IOException, String.valueOf(thrown.getCause()));
      assertFalse(thrown.getCause() instanceof Journal.Broken);
      assertEquals(0, await(next));
      assertEquals("[]\n", Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  @Test
  void aFailedSizeReadLeavesTheJournalHealthyWithoutWritingOrCutting() throws Exception {
    var channel = new AtomicReference<FileChannel>();
    var writes = new AtomicInteger();
    var cuts = new AtomicInteger();
    var flushes = new AtomicInteger();
    Journal.Flush flush =
        new Journal.Flush() {
          @Override
          public void write(FileChannel data, ByteBuffer bytes) throws IOException {
            channel.compareAndSet(null, data);
            writes.incrementAndGet();
            Journal.Flush.super.write(data, bytes);
          }

          @Override
          public void cut(FileChannel data, long size) throws IOException {
            cuts.incrementAndGet();
            Journal.Flush.super.cut(data, size);
          }

          @Override
          public void flush(FileChannel data) throws IOException {
            flushes.incrementAndGet();
            Journal.force(data);
          }
        };

    try (var journal = Journal.open(directory, flush)) {
      await(journal.append("a.jsonl", bytes("first")));
      int writesBefore = writes.get();
      int cutsBefore = cuts.get();
      int flushesBefore = flushes.get();
      channel.get().close();

      var failure =
          assertThrows(
              ExecutionException.class, () -> await(journal.append("a.jsonl", bytes("lost"))));

      assertTrue(
          failure.getCause() instanceof ClosedChannelException, String.valueOf(failure.getCause()));
      assertEquals(writesBefore, writes.get());
      assertEquals(cutsBefore, cuts.get());
      assertEquals(flushesBefore, flushes.get());
      assertEquals(
          "first\n", Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));

      assertEquals(0, await(journal.append("b.jsonl", bytes("next"))));
      assertEquals(
          "next\n", Files.readString(directory.resolve("b.jsonl"), StandardCharsets.UTF_8));
    }
  }

  @Test
  void aLineCutShortByAFailedWriteIsCutOffSoTheNextLineIsNotGluedOntoItsBytes() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      gate.tearNext(5);

      CompletableFuture<Long> torn = journal.append("a.jsonl", bytes("{\"n\":22}"));
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("{\"n\":3}"));

      assertThrows(ExecutionException.class, () -> await(torn));
      assertEquals("{\"n\":1}\n".length(), await(next));
      assertEquals(
          "{\"n\":1}\n{\"n\":3}\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
      assertEquals(
          List.of(new Journal.Span(0, 7), new Journal.Span(8, 7)), journal.scan("a.jsonl"));
    }
  }

  @Test
  void aNewFileWhoseFirstLineFailsIsLeftEmptyAndStartsOverWithTheNextLine() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      gate.tearNext(2);

      CompletableFuture<Long> torn = journal.start("t.jsonl", bytes("{\"n\":1}"));
      CompletableFuture<Long> next = journal.start("t.jsonl", bytes("{\"n\":2}"));

      assertThrows(ExecutionException.class, () -> await(torn));
      assertEquals(0, await(next));
      assertEquals(
          "{\"n\":2}\n", Files.readString(directory.resolve("t.jsonl"), StandardCharsets.UTF_8));
    }
  }

  @Test
  void aLineThatCannotBeCutOffBreaksTheJournalAndNoLaterLineIsWritten() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      // The line's flush fails, and so does the flush that would make the cut durable.
      gate.failFlushes(true, true);

      CompletableFuture<Long> failed = journal.append("a.jsonl", bytes("{\"n\":2}"));
      CompletableFuture<Long> later = journal.append("a.jsonl", bytes("{\"n\":3}"));
      CompletableFuture<Long> other = journal.append(Journal.REGISTRY, bytes("{\"n\":4}"));

      for (CompletableFuture<Long> line : List.of(failed, later, other)) {
        ExecutionException thrown = assertThrows(ExecutionException.class, () -> await(line));
        assertTrue(thrown.getCause() instanceof Journal.Broken, String.valueOf(thrown.getCause()));
      }
      assertFalse(Files.exists(directory.resolve(Journal.REGISTRY)));
      assertEquals(
          "{\"n\":1}\n", Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  /// The caller that gives up on a stalled line never waits for the disk, not even for the cut,
  /// which waits for the same writeback as the flush.
  @Test
  void aStalledLineIsCutOffOnAThreadOfItsOwnAndTheLineAfterItTakesItsPlace() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      gate.holdNext();
      gate.holdNextCut();
      CompletableFuture<Long> stalled = journal.append("a.jsonl", bytes("{\"n\":2}"));
      gate.awaitHeld();

      CompletableFuture<Void> cut =
          assertTimeoutPreemptively(Duration.ofSeconds(5), () -> journal.cutStalled(stalled));
      gate.awaitCutHeld();

      assertNotNull(cut);
      assertFalse(cut.isDone());
      assertEquals(
          "{\"n\":1}\n{\"n\":2}\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));

      gate.releaseCut();
      await(cut);

      assertEquals(
          "{\"n\":1}\n", Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));

      // The disk answers late: the next line is appended to the cut file, not to the stalled bytes.
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("[]"));
      gate.release();

      assertEquals("{\"n\":1}\n".length(), await(next));
      assertEquals(
          "{\"n\":1}\n[]\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  /// A cut that arrives after the flush it names answered leaves alone the line that follows, which
  /// is the line that tells the truth.
  @Test
  void aLateCutForALineWhoseFlushAnsweredNeverRemovesTheLineAfterIt() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      // The file's first line also flushes the directory, so it is written before the flushes are
      // held.
      await(journal.append("a.jsonl", bytes("{\"n\":0}")));
      gate.holdNext();
      gate.holdNext();
      CompletableFuture<Long> first = journal.append("a.jsonl", bytes("{\"n\":1}"));
      CompletableFuture<Long> second = journal.append("a.jsonl", bytes("{\"n\":2}"));
      gate.awaitHeld();
      gate.release();
      await(first);
      gate.awaitHeld();

      await(journal.cutStalled(first));

      assertEquals(
          "{\"n\":0}\n{\"n\":1}\n{\"n\":2}\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
      gate.release();
      assertEquals("{\"n\":0}\n{\"n\":1}\n".length(), await(second));
    }
  }

  /// The other half of the lock: while a cut holds it, the writer cannot leave the stalled flush,
  /// so the line that tells the truth is written only after the cut and is never cut with it.
  @Test
  void theLineAfterAHeldCutWaitsForTheCut() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      gate.holdNext();
      gate.holdNextCut();
      CompletableFuture<Long> stalled = journal.append("a.jsonl", bytes("{\"n\":2}"));
      gate.awaitHeld();
      CompletableFuture<Void> cut = journal.cutStalled(stalled);
      gate.awaitCutHeld();
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("[]"));

      // The disk answers the stalled flush while the cut is still held.
      gate.release();

      assertThrows(TimeoutException.class, () -> next.get(300, TimeUnit.MILLISECONDS));
      gate.releaseCut();
      await(cut);

      assertEquals("{\"n\":1}\n".length(), await(next));
      assertEquals(
          "{\"n\":1}\n[]\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  /// A retractable line given up on while its write is held is never flushed, although the cut it
  /// asks for found no flush under way: the writer thread cuts it once the write returns, and the
  /// next line takes its place.
  @Test
  void aRetractableLineGivenUpOnBeforeItsFlushBeganIsCutOffInsteadOfFlushed() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      gate.holdNextWrite();
      CompletableFuture<Long> line = journal.appendRetractable("a.jsonl", bytes("{\"n\":2}"));
      gate.awaitWriteHeld();
      line.completeExceptionally(new TimeoutException("given up"));
      await(journal.cutStalled(line));
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("[]"));

      gate.releaseWrite();

      assertEquals("{\"n\":1}\n".length(), await(next));
      assertEquals(
          "{\"n\":1}\n[]\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  /// A retractable line whose flush answers only after it was given up on is cut off before the
  /// next line is written, so a cut asked after that, which finds no flush under way, misses
  /// nothing.
  @Test
  void aRetractableLineWhoseFlushAnsweredAfterItWasGivenUpOnIsCutOff() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append("a.jsonl", bytes("{\"n\":1}")));
      gate.holdNext();
      CompletableFuture<Long> line = journal.appendRetractable("a.jsonl", bytes("{\"n\":2}"));
      gate.awaitHeld();
      line.completeExceptionally(new TimeoutException("given up"));

      gate.release();
      CompletableFuture<Long> next = journal.append("a.jsonl", bytes("[]"));

      assertEquals("{\"n\":1}\n".length(), await(next));
      await(journal.cutStalled(line));
      assertEquals(
          "{\"n\":1}\n[]\n",
          Files.readString(directory.resolve("a.jsonl"), StandardCharsets.UTF_8));
    }
  }

  @Test
  void linesOfDifferentFilesKeepTheOrderTheyWereQueuedIn() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      gate.holdNext();
      CompletableFuture<Long> a = journal.append("a.jsonl", bytes("1"));
      CompletableFuture<Long> b = journal.append("b.jsonl", bytes("2"));
      gate.awaitHeld();

      assertFalse(Files.exists(directory.resolve("b.jsonl")), "b waits behind a's flush");

      gate.release();
      await(a);
      await(b);

      assertTrue(Files.exists(directory.resolve("b.jsonl")));
    }
  }

  @Test
  void aNewFileSyncsItsDirectoryEntryAndAnEmptiedFileStartsOver() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.start("t.jsonl", bytes("old")));
      int afterFirst = gate.flushes();
      await(journal.start("t.jsonl", bytes("new")));

      // One flush for the line and one for the directory that holds the file's name.
      assertEquals(2, afterFirst);
      assertEquals("new\n", Files.readString(directory.resolve("t.jsonl"), StandardCharsets.UTF_8));
    }
  }

  @Test
  void theFirstLineAppendedToAFreshFileSyncsTheDirectoryAndLaterLinesDoNot() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      await(journal.append(Journal.REGISTRY, bytes("first")));
      List<Boolean> afterFirst = gate.flushedDirectories();
      await(journal.append(Journal.REGISTRY, bytes("second")));

      // One flush for the line, then one for the directory that holds the file's name.
      assertEquals(List.of(false, true), afterFirst);
      assertEquals(List.of(false, true, false), gate.flushedDirectories());
    }
  }

  @Test
  void theFirstLineOfAFreshFileIsNotConfirmedUntilTheDirectoryFlushReturns() throws Exception {
    var gate = new GatedFlush();
    try (var journal = Journal.open(directory, gate)) {
      gate.failFlushes(false, true);

      CompletableFuture<Long> line = journal.append(Journal.REGISTRY, bytes("first"));

      assertThrows(ExecutionException.class, () -> await(line));
      assertEquals(
          "", Files.readString(directory.resolve(Journal.REGISTRY), StandardCharsets.UTF_8));
    }
  }

  @Test
  void scanIgnoresALastLineWithoutANewline() throws Exception {
    Files.writeString(directory.resolve("a.jsonl"), "{}\n[]\n{\"cut", StandardCharsets.UTF_8);
    try (var journal = new Journal(directory, Journal::force)) {
      assertEquals(
          List.of(new Journal.Span(0, 2), new Journal.Span(3, 2)), journal.scan("a.jsonl"));
    }
  }

  @Test
  void aFileThatIsNotThereHasNoLines() throws Exception {
    try (var journal = new Journal(directory, Journal::force)) {
      assertEquals(List.of(), journal.scan("none.jsonl"));
    }
  }

  @Test
  void openingCutsACutLineOffTheRegistrySoTheNextLineStartsFresh() throws Exception {
    Files.writeString(
        directory.resolve(Journal.REGISTRY), "{\"a\":1}\n{\"cut", StandardCharsets.UTF_8);
    try (var journal = Journal.open(directory, Journal::force)) {
      await(journal.append(Journal.REGISTRY, bytes("{\"b\":2}")));

      assertEquals(
          "{\"a\":1}\n{\"b\":2}\n",
          Files.readString(directory.resolve(Journal.REGISTRY), StandardCharsets.UTF_8));
    }
  }

  @Test
  void openingCutsAWholeFileThatHoldsOnlyACutLine() throws Exception {
    Files.writeString(directory.resolve(Journal.REGISTRY), "{\"cut", StandardCharsets.UTF_8);
    try (var journal = Journal.open(directory, Journal::force)) {
      assertEquals(List.of(), journal.scan(Journal.REGISTRY));
      assertEquals(0, Files.size(directory.resolve(Journal.REGISTRY)));
    }
  }

  @Test
  void aTransactionFileStaysOpenForAppendsUntilTheNextTransactionStarts() throws Exception {
    try (var journal = Journal.open(directory, Journal::force)) {
      await(journal.start("tx-1.jsonl", bytes("first")));
      await(journal.append("tx-1.jsonl", bytes("again")));
      await(journal.start("tx-2.jsonl", bytes("second")));
      // The earlier file is closed now, and can still be appended to: it is reopened.
      await(journal.append("tx-1.jsonl", bytes("late")));

      assertEquals(
          "first\nagain\nlate\n",
          Files.readString(directory.resolve("tx-1.jsonl"), StandardCharsets.UTF_8));
    }
  }
}
