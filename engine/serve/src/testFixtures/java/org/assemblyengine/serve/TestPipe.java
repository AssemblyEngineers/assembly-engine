package org.assemblyengine.serve;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;

/// A pipe in memory whose reader waits for bytes and reads the end once the writer closes it, and
/// whose writer never waits unless the pipe is given a capacity: then it waits while the pipe is
/// full, as a client that reads nothing makes an operating system's pipe wait.
final class TestPipe {
  private final Deque<Byte> bytes = new ArrayDeque<>();
  private final int capacity;
  private final CountDownLatch full;
  private boolean closed;
  private long bytesWritten;
  private long readsStarted;
  // A buffered reader can drain the pipe before handling what it read.
  private long readAtEmpty = -1;

  /// A pipe that holds any number of bytes.
  TestPipe() {
    this(Integer.MAX_VALUE);
  }

  /// A pipe that holds at most `capacity` bytes before its writer waits.
  TestPipe(int capacity) {
    this(capacity, new CountDownLatch(0));
  }

  TestPipe(int capacity, CountDownLatch full) {
    this.capacity = capacity;
    this.full = full;
  }

  /// The end the writer writes.
  OutputStream output() {
    return new OutputStream() {
      @Override
      public void write(int value) throws IOException {
        put((byte) value);
      }

      @Override
      public void close() {
        TestPipe.this.close();
      }
    };
  }

  /// The end the reader reads.
  InputStream input() {
    return new InputStream() {
      @Override
      public int read() throws IOException {
        return take();
      }

      @Override
      public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
          return 0;
        }
        int first = take();
        if (first < 0) {
          return -1;
        }
        buffer[offset] = (byte) first;
        int count = 1;
        while (count < length && available() > 0) {
          buffer[offset + count++] = (byte) take();
        }
        return count;
      }

      @Override
      public int available() {
        return TestPipe.this.available();
      }

      @Override
      public void close() {
        TestPipe.this.close();
      }
    };
  }

  /// Ends the pipe: the reader reads what is left and then the end, and a writer fails.
  synchronized void close() {
    closed = true;
    notifyAll();
  }

  /// How many bytes wait to be read.
  synchronized int available() {
    return bytes.size();
  }

  synchronized long readsStarted() {
    return readsStarted;
  }

  void awaitReadAfter(long previous) throws InterruptedException {
    TestWait.until(this, () -> readsStarted > previous, "the next pipe read");
  }

  /// With one reader and a complete frame already written, only a read for a later frame can wait
  /// beyond this position.
  synchronized void awaitReadPastWrites() throws InterruptedException {
    long position = bytesWritten;
    TestWait.until(this, () -> readAtEmpty >= position, "a pipe read past byte " + position);
  }

  private synchronized void put(byte value) throws IOException {
    if (bytes.size() >= capacity && !closed) {
      full.countDown();
    }
    awaitWhile(() -> bytes.size() >= capacity && !closed);
    if (closed) {
      throw new IOException("the pipe is closed");
    }
    bytes.addLast(value);
    bytesWritten++;
    notifyAll();
  }

  private synchronized int take() throws IOException {
    readsStarted++;
    if (bytes.isEmpty()) {
      readAtEmpty = bytesWritten;
      notifyAll();
    }
    awaitWhile(() -> bytes.isEmpty() && !closed);
    if (bytes.isEmpty()) {
      return -1;
    }
    int value = bytes.removeFirst() & 0xff;
    notifyAll();
    return value;
  }

  private void awaitWhile(BooleanSupplier waiting) throws InterruptedIOException {
    try {
      while (waiting.getAsBoolean()) {
        wait();
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new InterruptedIOException("the wait for the pipe was interrupted");
    }
  }
}
