package org.assemblyengine.sync.core;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/// The journal files of the sync mod: JSON lines appended by one writer thread, each append
/// confirmed only after its flush.
///
/// The directory holds one file per transaction and one file, [#REGISTRY], with the lines that
/// record every transaction's state. Nothing here is ever deleted, because the mod keeps the state
/// of every transaction it accepted for as long as the world exists.
///
/// The durability invariant: an append is confirmed, by completing its future with the offset the
/// line begins at, only after the line and its newline are written and the flush that forces them
/// to storage has returned. The first line of a file, whether [#start] or [#append] creates the
/// file, also waits for the flush of the directory, which makes the file's entry durable. So a
/// caller that acts on a confirmation, such as counting a batch's cells as written, may rely on the
/// line surviving a crash, and in the run that writes a line a cell counts as written only after
/// that. A restart that fails a transaction with `stopped` counts every complete batch line of it.
///
/// A line is complete when it ends in a newline. A crash can leave a last line cut short, and
/// reading ignores it: its flush was never confirmed. A line whose write or flush fails in a
/// running journal is cut off again, so no later line is appended to its bytes and a restart never
/// finds a line that was answered as failed.
final class Journal implements AutoCloseable {
  /// The file with the state lines of every transaction.
  static final String REGISTRY = "transactions.jsonl";

  private static final int READ_BLOCK = 1 << 16;
  private static final byte NEWLINE = '\n';
  private static final byte[] NO_LINE = new byte[0];
  private static final long CLOSE_WAIT_MILLIS = 30_000;

  /// How a write is made durable. The journal calls it after each line, and a confirmation waits
  /// for it; a test replaces it to stall or fail a flush.
  @FunctionalInterface
  interface Flush {
    /// Forces everything written to the channel, and its metadata, to the storage.
    void flush(FileChannel channel) throws IOException;

    /// Writes all the bytes to a file, which one call of a channel need not. Like a flush, it can
    /// wait for the disk; a test replaces it to hold a write.
    default void write(FileChannel channel, ByteBuffer bytes) throws IOException {
      while (bytes.hasRemaining()) {
        channel.write(bytes);
      }
    }

    /// Cuts a file back to a size. Like a flush, it can wait for the disk; a test replaces it to
    /// hold a cut.
    default void cut(FileChannel channel, long size) throws IOException {
      channel.truncate(size);
    }
  }

  /// Where one complete line of a file lies.
  ///
  /// @param offset the byte at which the line begins
  /// @param length the line's length in bytes, without its newline
  record Span(long offset, int length) {}

  /// The failure of a line the journal could not cut off its file, and of every line after it: the
  /// end of the file is unknown, so what a restart reads from it cannot be trusted to match what a
  /// client was told. The caller shuts the server down, and the next start restores from the
  /// registry as it was.
  static final class Broken extends IOException {
    private static final long serialVersionUID = 1L;

    Broken(String message) {
      super(message);
    }

    Broken(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /// What the writer thread is asked to do with a file.
  private enum Mode {
    START,
    APPEND,
    /// Appends a line that is cut off again when the caller gave up on it before its flush answered
    /// ([#appendRetractable]).
    RETRACTABLE,
    STOP
  }

  /// The confirmation of one line, numbered so that [#cutStalled] can name the line: futures have
  /// no equality of their own to compare.
  private static final class Confirmation extends CompletableFuture<Long> {
    final long ticket;

    Confirmation(long ticket) {
      this.ticket = ticket;
    }
  }

  /// One request to the writer thread, with the future its confirmation completes.
  private static final class Job {
    final String file;
    final Mode mode;
    final byte[] line;
    final Confirmation done;

    /// Makes a job whose confirmation carries the ticket.
    Job(String file, Mode mode, byte[] line, long ticket) {
      this.file = file;
      this.mode = mode;
      this.line = line;
      this.done = new Confirmation(ticket);
    }
  }

  /// Whether the writer thread waits for a flush.
  private sealed interface Flight permits Idle, InFlight {}

  /// No flush is under way.
  private enum Idle implements Flight {
    NOTHING
  }

  /// A line that is whole in its file and not yet confirmed: the number of its confirmation, the
  /// channel it was written to and the offset at which it begins.
  private record InFlight(long ticket, FileChannel channel, long offset) implements Flight {}

  private final Path directory;
  private final Flush flush;
  private final BlockingQueue<Job> jobs = new LinkedBlockingQueue<>();
  private final AtomicBoolean started = new AtomicBoolean();
  private final Thread writer = new Thread(this::run, "assembly-sync-journal");
  private final Object flushLock = new Object();
  private final AtomicLong tickets = new AtomicLong();
  // Read and set by the writer thread only.
  private boolean broken;
  // The flush under way. Guarded by flushLock, which a cut holds from the check to the end of its
  // truncation, so a cut never lands on a line the writer thread has moved past.
  private Flight flushing = Idle.NOTHING;

  Journal(Path directory, Flush flush) {
    this.directory = directory;
    this.flush = flush;
    this.writer.setDaemon(true);
  }

  /// Opens the journal in a directory, which it creates when it is not there, and drops from the
  /// registry a last line that a crash cut short, so that the next line starts on a fresh one.
  static Journal open(Path directory, Flush flush) throws IOException {
    Files.createDirectories(directory);
    var journal = new Journal(directory, flush);
    journal.dropCutLine(REGISTRY);
    return journal;
  }

  /// A flush that forces the data and the metadata to the storage.
  static void force(FileChannel channel) throws IOException {
    channel.force(true);
  }

  /// Creates the file, or empties one a crash left, writes its first line and confirms it by
  /// completing the future with the offset 0 once the file and its directory entry are durable.
  CompletableFuture<Long> start(String file, byte[] line) {
    return submit(new Job(file, Mode.START, line, tickets.incrementAndGet()));
  }

  /// Appends a line and confirms it by completing the future, once the flush is done, with the
  /// offset at which the line begins. The future completes exceptionally when the write or the
  /// flush fails. The first line of a file is confirmed only after the flush of the directory too.
  CompletableFuture<Long> append(String file, byte[] line) {
    return submit(new Job(file, Mode.APPEND, line, tickets.incrementAndGet()));
  }

  /// Appends a line as [#append] does, for a caller that must never leave the line to be read once
  /// it gave up on the confirmation, as by `orTimeout`. A line given up on before its flush begins
  /// is cut off instead of flushed, and one whose flush answers only after it was given up on is
  /// cut off then, both on the writer thread and the way a failed line is. [#cutStalled] cuts the
  /// line while its flush is under way.
  CompletableFuture<Long> appendRetractable(String file, byte[] line) {
    return submit(new Job(file, Mode.RETRACTABLE, line, tickets.incrementAndGet()));
  }

  /// Finishes the lines queued so far and stops the writer thread. A flush that does not return
  /// within the stall time is not waited for any longer, so a stopping server cannot hang on a disk
  /// that does not answer.
  @Override
  public void close() {
    if (!started.get()) {
      return;
    }
    jobs.add(new Job("", Mode.STOP, NO_LINE, tickets.incrementAndGet()));
    try {
      writer.join(CLOSE_WAIT_MILLIS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /// Queues a job, starting the writer thread with the first one.
  private CompletableFuture<Long> submit(Job job) {
    if (started.compareAndSet(false, true)) {
      writer.start();
    }
    jobs.add(job);
    return job.done;
  }

  /// The writer thread: one job at a time, in the order they were queued.
  private void run() {
    var open = new LinkedHashMap<String, FileChannel>();
    try {
      Job job = jobs.take();
      while (job.mode != Mode.STOP) {
        perform(job, open);
        job = jobs.take();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } finally {
      closeAll(open);
    }
  }

  /// Writes one line, flushes it, and completes the job's future: with the offset the line begins
  /// at, or with the failure. A line whose write or flush failed is cut off its file again, so that
  /// neither its bytes nor the line after it can be read back as a line a client was promised. When
  /// the cut fails too, the end of the file is unknown and the journal takes no more lines.
  private void perform(Job job, Map<String, FileChannel> open) {
    FileChannel channel;
    long offset;
    try {
      if (broken) {
        throw new Broken("the journal takes no more lines after a cut failed");
      }
      channel = channelFor(job, open);
      offset = channel.size();
    } catch (IOException e) {
      job.done.completeExceptionally(e);
      return;
    }

    try {
      write(channel, job.line);
      write(channel, new byte[] {NEWLINE});
      awaitFlush(job, channel, offset);
      if (!job.done.complete(offset) && job.mode == Mode.RETRACTABLE) {
        throw new IOException("the line was given up on before its flush answered");
      }
    } catch (IOException e) {
      job.done.completeExceptionally(cutBack(channel, offset, e));
    }
  }

  /// Flushes a line that is whole in its file, and notes that the flush is under way so that
  /// [#cutStalled] can find the line while the writer thread waits for the disk. A retractable line
  /// already given up on is not flushed but failed, so that it is cut off.
  private void awaitFlush(Job job, FileChannel channel, long offset) throws IOException {
    synchronized (flushLock) {
      // A caller gives up on a line before it asks for the cut, so a cut that took the lock first
      // and found no flush under way has left the line to this check.
      if (job.mode == Mode.RETRACTABLE && job.done.isDone()) {
        throw new IOException("the line was given up on before its flush began");
      }
      flushing = new InFlight(job.done.ticket, channel, offset);
    }
    try {
      flush.flush(channel);
      if (offset == 0) {
        syncDirectory();
      }
    } finally {
      synchronized (flushLock) {
        flushing = Idle.NOTHING;
      }
    }
  }

  /// Cuts a line off its file when its flush is still under way, for a caller that gave up on the
  /// flush. The line is named by the future its append returned. A flush that does not answer
  /// leaves the line in the file, where a restart would read it although the caller has acted as if
  /// it was never made durable, and the line that tells the truth waits behind the flush. The cut
  /// reaches the file for any reader after a clean stop or a killed process; a power loss can keep
  /// the line and lose the unflushed cut. Nothing flushes the cut, because the disk does not
  /// answer.
  ///
  /// Never touches the disk on the calling thread: a truncation waits for the same writeback as the
  /// stalled flush, so the cut runs on a thread of its own, which may wait as long as the disk
  /// does. It holds [#flushLock] from the check to the end of the truncation, and the writer thread
  /// takes the lock to leave the flush, so the line that follows is written only after the cut and
  /// a late cut never reaches it. A line whose flush is not under way, because its write has not
  /// returned or its flush answered, is left alone here. The writer thread cuts such a line off
  /// itself when it was appended with [#appendRetractable] and given up on, so it cannot land and
  /// read as written.
  ///
  /// @return a future that completes when the cut thread is done, exceptionally when the cut failed
  CompletableFuture<Void> cutStalled(CompletableFuture<Long> line) {
    if (!(line instanceof Confirmation confirmation)) {
      throw new IllegalArgumentException("the line was not made by this journal");
    }
    return CompletableFuture.runAsync(
        () -> {
          try {
            cutIfFlushing(confirmation.ticket);
          } catch (IOException e) {
            throw new UncheckedIOException("a stalled journal line could not be cut off", e);
          }
        },
        Journal::startCutThread);
  }

  private static void startCutThread(Runnable task) {
    var thread = new Thread(task, "assembly-sync-journal-cut");
    thread.setDaemon(true);
    thread.start();
  }

  /// Cuts the line off its file if it is the one whose flush is under way, holding the lock the
  /// writer thread needs to leave the flush.
  private void cutIfFlushing(long ticket) throws IOException {
    synchronized (flushLock) {
      if (flushing instanceof InFlight stalled && stalled.ticket() == ticket) {
        flush.cut(stalled.channel(), stalled.offset());
      }
    }
  }

  /// Cuts a failed line off its file and makes the cut durable. Returns the failure to report,
  /// which is a [Broken] when the cut did not hold.
  private IOException cutBack(FileChannel channel, long offset, IOException failure) {
    try {
      flush.cut(channel, offset);
      flush.flush(channel);
      return failure;
    } catch (IOException cut) {
      broken = true;
      var stuck = new Broken("a failed journal line could not be cut off its file", failure);
      stuck.addSuppressed(cut);
      return stuck;
    }
  }

  /// The channel a job writes to. A new transaction's file closes the files of the transactions
  /// before it, which only one at a time is writing, so open files never pile up.
  private FileChannel channelFor(Job job, Map<String, FileChannel> open) throws IOException {
    if (job.mode == Mode.START) {
      closeTransactionFiles(open);
      FileChannel created =
          FileChannel.open(
              directory.resolve(job.file),
              StandardOpenOption.CREATE,
              StandardOpenOption.TRUNCATE_EXISTING,
              StandardOpenOption.WRITE);
      open.put(job.file, created);
      return created;
    }
    FileChannel known = open.get(job.file);
    if (known != null) {
      return known;
    }
    FileChannel appended =
        FileChannel.open(
            directory.resolve(job.file),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            StandardOpenOption.APPEND);
    open.put(job.file, appended);
    return appended;
  }

  /// Writes all the bytes.
  private void write(FileChannel channel, byte[] bytes) throws IOException {
    flush.write(channel, ByteBuffer.wrap(bytes));
  }

  /// Makes the directory entry of a file's first line durable, which flushing the file does not.
  private void syncDirectory() throws IOException {
    // Survey only: Windows refuses to open a directory as a channel.
    if (java.io.File.separatorChar == '\\') return;
    try (FileChannel dir = FileChannel.open(directory, StandardOpenOption.READ)) {
      flush.flush(dir);
    }
  }

  /// Closes every open file but the registry.
  private static void closeTransactionFiles(Map<String, FileChannel> open) throws IOException {
    var stale = new ArrayList<>(open.entrySet());
    for (Map.Entry<String, FileChannel> entry : stale) {
      if (!entry.getKey().equals(REGISTRY)) {
        open.remove(entry.getKey());
        entry.getValue().close();
      }
    }
  }

  /// Closes every open file, and reports the first that fails to close once all were tried.
  private static void closeAll(Map<String, FileChannel> open) {
    UncheckedIOException failure = null;
    for (FileChannel channel : open.values()) {
      try {
        channel.close();
      } catch (IOException e) {
        if (failure == null) {
          failure = new UncheckedIOException("a journal file did not close", e);
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    if (failure != null) {
      throw failure;
    }
  }

  /// Returns where each complete line of a file lies, in order. A file that is not there has none.
  List<Span> scan(String file) throws IOException {
    return scan(file, Integer.MAX_VALUE);
  }

  /// The first complete line alone, for a completed transaction whose batches will not be restored.
  List<Span> firstLine(String file) throws IOException {
    return scan(file, 1);
  }

  /// Stops at the requested line so checking an inverse never reads the original's batch history.
  private List<Span> scan(String file, int limit) throws IOException {
    Path path = directory.resolve(file);
    var spans = new ArrayList<Span>();
    if (!Files.isRegularFile(path)) {
      return spans;
    }
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
      ByteBuffer block = ByteBuffer.allocate(READ_BLOCK);
      long position = 0;
      long lineStart = 0;
      while (channel.read(block, position) > 0) {
        block.flip();
        for (int i = 0; i < block.limit(); i++) {
          if (block.get(i) == NEWLINE) {
            long end = position + i;
            spans.add(new Span(lineStart, Math.toIntExact(end - lineStart)));
            if (spans.size() == limit) {
              return spans;
            }
            lineStart = end + 1;
          }
        }
        position += block.limit();
        block.clear();
      }
    }
    return spans;
  }

  /// Reads one line that [#scan] found.
  byte[] read(String file, Span span) throws IOException {
    try (FileChannel channel = FileChannel.open(directory.resolve(file), StandardOpenOption.READ)) {
      ByteBuffer line = ByteBuffer.allocate(span.length());
      while (line.hasRemaining()) {
        if (channel.read(line, span.offset() + line.position()) < 0) {
          throw new IOException("the file " + file + " ends inside a line");
        }
      }
      return line.array();
    }
  }

  /// Cuts a last line that has no newline off the file, so that an append starts a line of its own.
  private void dropCutLine(String file) throws IOException {
    Path path = directory.resolve(file);
    if (!Files.isRegularFile(path)) {
      return;
    }
    List<Span> spans = scan(file);
    long complete = 0;
    if (!spans.isEmpty()) {
      Span last = spans.get(spans.size() - 1);
      complete = last.offset() + last.length() + 1;
    }

    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
      if (channel.size() > complete) {
        flush.cut(channel, complete);
        flush.flush(channel);
      }
    }
  }
}
