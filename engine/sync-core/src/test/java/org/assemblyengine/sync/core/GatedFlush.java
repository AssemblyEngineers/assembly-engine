package org.assemblyengine.sync.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.NonReadableChannelException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/// A journal flush a test controls: it can hold the next flush, the next cut or the next write
/// until released, fail a flush, and simulate a killed server, which loses every byte that no
/// confirmed flush covered.
///
/// A flush counts as durable when it returns. Killing the server cuts each journal file back to the
/// size it had at its last confirmed flush, optionally keeping a few bytes of what came after, as a
/// crash in the middle of a write leaves them.
final class GatedFlush implements Journal.Flush {
  private final Map<FileChannel, Long> durable = new LinkedHashMap<>();
  // Every hold not yet released, oldest first, and the ones no flush has reached yet.
  private final Deque<CountDownLatch> holds = new ArrayDeque<>();
  private final Deque<CountDownLatch> unreached = new ArrayDeque<>();
  private CountDownLatch cutGate = new CountDownLatch(0);
  private boolean holdNextCut;
  private CountDownLatch writeGate = new CountDownLatch(0);
  private boolean holdNextWrite;
  private int writesHeld;
  private final Queue<Boolean> outcomes = new ArrayDeque<>();
  private int tear;
  private int tearSkip;
  private boolean killed;
  private int flushes;
  // For each flush asked for, in order, whether its channel is a directory.
  private final List<Boolean> onDirectory = new ArrayList<>();
  private int held;
  private int cutsHeld;
  private int cuts;

  /// Holds the next flush that no earlier [#holdNext] holds, until [#release].
  synchronized void holdNext() {
    var hold = new CountDownLatch(1);
    holds.add(hold);
    unreached.add(hold);
  }

  /// Lets the oldest held flush go on.
  synchronized void release() {
    CountDownLatch oldest = holds.poll();
    if (oldest != null) {
      oldest.countDown();
    }
  }

  /// Holds the next cut until [#releaseCut]. A cut is a truncation the journal makes, which like a
  /// flush waits for the disk.
  synchronized void holdNextCut() {
    cutGate = new CountDownLatch(1);
    holdNextCut = true;
  }

  /// Lets the held cut go on.
  void releaseCut() {
    cutGate.countDown();
  }

  /// Waits until a cut is held, which means the thread that cuts has reached the truncation.
  void awaitCutHeld() throws InterruptedException {
    awaitReached(() -> cutsHeld > 0, "no cut was held");
  }

  /// Waits until a cut has returned, which means the file is cut.
  void awaitCutDone() throws InterruptedException {
    awaitReached(() -> cuts > 0, "no cut returned");
  }

  /// Holds the next write until [#releaseWrite], before any of its bytes reach the file. Like a
  /// flush, a write can wait for the disk.
  synchronized void holdNextWrite() {
    writeGate = new CountDownLatch(1);
    holdNextWrite = true;
  }

  /// Lets the held write go on.
  void releaseWrite() {
    writeGate.countDown();
  }

  /// Waits until a write is held, which means the writer thread has begun a line.
  void awaitWriteHeld() throws InterruptedException {
    awaitReached(() -> writesHeld > 0, "no write was held");
  }

  private void awaitReached(BooleanSupplier reached, String message) throws InterruptedException {
    for (int attempt = 0; attempt < 5000; attempt++) {
      synchronized (this) {
        if (reached.getAsBoolean()) {
          return;
        }
      }
      TimeUnit.MILLISECONDS.sleep(1);
    }
    throw new AssertionError(message);
  }

  /// Fails the next flush with an I/O error, after the whole line and its newline are down.
  synchronized void failNext() {
    failFlushes(true);
  }

  /// Decides the outcome of each of the next flushes, in order: true fails it. The journal flushes
  /// once after a line, and once more to make the cut of a line that failed durable, so a script
  /// can fail a line and let its cut hold, or fail both.
  synchronized void failFlushes(boolean... fails) {
    for (boolean fail : fails) {
      outcomes.add(fail);
    }
  }

  /// Fails the next flush as a full disk does in the middle of a write: the last `bytes` bytes of
  /// the file are gone, so the line it holds ends short of its newline.
  synchronized void tearNext(int bytes) {
    tearAfter(0, bytes);
  }

  /// Lets `flushes` flushes go through, then tears the next as [#tearNext] does.
  synchronized void tearAfter(int flushes, int bytes) {
    tearSkip = flushes;
    tear = bytes;
  }

  /// How many flushes were asked for.
  synchronized int flushes() {
    return flushes;
  }

  /// For each flush asked for, in order, whether it was on a directory rather than a file.
  synchronized List<Boolean> flushedDirectories() {
    return List.copyOf(onDirectory);
  }

  /// Waits until a flush is held, which means the writer thread has written its line.
  void awaitHeld() throws InterruptedException {
    for (int attempt = 0; attempt < 5000; attempt++) {
      synchronized (this) {
        if (held > 0) {
          return;
        }
      }
      TimeUnit.MILLISECONDS.sleep(1);
    }
    throw new AssertionError("no flush was held");
  }

  @Override
  public void flush(FileChannel channel) throws IOException {
    CountDownLatch waiting;
    synchronized (this) {
      flushes++;
      onDirectory.add(isDirectory(channel));
      track(channel);
      if (tear > 0 && tearSkip-- == 0) {
        int cut = tear;
        tear = 0;
        channel.truncate(Math.max(0, channel.size() - cut));
        throw new IOException("a write was cut short on purpose");
      }
      if (Boolean.TRUE.equals(outcomes.poll())) {
        throw new IOException("a flush failed on purpose");
      }
      waiting = unreached.poll();
      if (waiting != null) {
        held++;
      }
    }
    try {
      if (waiting != null) {
        waiting.await();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while a flush was held", e);
    }
    synchronized (this) {
      if (waiting != null) {
        held--;
      }
      if (killed) {
        throw new IOException("the server was killed");
      }
      remember(channel);
    }
  }

  @Override
  public void cut(FileChannel channel, long size) throws IOException {
    CountDownLatch waiting = null;
    synchronized (this) {
      if (holdNextCut) {
        holdNextCut = false;
        cutsHeld++;
        waiting = cutGate;
      }
    }
    try {
      if (waiting != null) {
        waiting.await();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while a cut was held", e);
    }
    channel.truncate(size);
    synchronized (this) {
      if (waiting != null) {
        cutsHeld--;
      }
      cuts++;
    }
  }

  @Override
  public void write(FileChannel channel, ByteBuffer bytes) throws IOException {
    CountDownLatch waiting = null;
    synchronized (this) {
      if (holdNextWrite) {
        holdNextWrite = false;
        writesHeld++;
        waiting = writeGate;
      }
    }
    try {
      if (waiting != null) {
        waiting.await();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted while a write was held", e);
    }
    Journal.Flush.super.write(channel, bytes);
    synchronized (this) {
      if (waiting != null) {
        writesHeld--;
      }
    }
  }

  /// The journal opens a directory to read and a file to write only. Reading a directory fails with
  /// an I/O error, where a file's channel refuses the read for not being readable.
  private static boolean isDirectory(FileChannel channel) {
    try {
      channel.read(ByteBuffer.allocate(1), 0);
      return false;
    } catch (NonReadableChannelException e) {
      return false;
    } catch (IOException e) {
      return true;
    }
  }

  /// Starts watching a file, whose bytes count as lost until a flush covers them. A directory has
  /// no size, and no line to lose.
  private void track(FileChannel channel) {
    try {
      channel.size();
      durable.putIfAbsent(channel, 0L);
    } catch (IOException e) {
      durable.remove(channel);
    }
  }

  /// Notes how much of a file the flush that just returned covers.
  private void remember(FileChannel channel) {
    try {
      durable.put(channel, channel.size());
    } catch (IOException e) {
      durable.remove(channel);
    }
  }

  /// Kills the server: every journal file loses what no confirmed flush covered, except the first
  /// `tornBytes` bytes of it. Any flush still held fails when released.
  synchronized void kill(int tornBytes) throws IOException {
    killed = true;
    for (Map.Entry<FileChannel, Long> file : durable.entrySet()) {
      FileChannel channel = file.getKey();
      // A channel the journal closed is a directory, or a file it finished with, and it no
      // longer writes anything.
      if (channel.isOpen()) {
        channel.truncate(Math.min(channel.size(), file.getValue() + tornBytes));
      }
    }
    releaseAll();
  }

  /// Lets every held flush, the held cut and the held write go on, so a test that failed cannot
  /// leave a thread waiting for ever.
  synchronized void releaseAll() {
    for (CountDownLatch hold : holds) {
      hold.countDown();
    }
    holds.clear();
    cutGate.countDown();
    writeGate.countDown();
  }
}
