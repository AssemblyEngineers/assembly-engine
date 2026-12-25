package org.assemblyengine.cli;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;

/// A bounded pipe in memory between two threads of the host, which blocks as a pipe between two
/// processes does. Unlike the JDK's piped streams it does not care which threads use it.
final class HostPipe {
  private static final int SIZE = 1 << 16;

  private final byte[] bytes = new byte[SIZE];
  private int start;
  private int count;
  private boolean writerClosed;
  private boolean readerClosed;

  /// The end that reads. Closing it fails the writer, as a process that ended does.
  InputStream input() {
    return new InputStream() {
      @Override
      public int read() throws IOException {
        var one = new byte[1];
        return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
      }

      @Override
      public int read(byte[] to, int offset, int length) throws IOException {
        return take(to, offset, length);
      }

      @Override
      public int available() {
        synchronized (HostPipe.this) {
          return count;
        }
      }

      @Override
      public void close() {
        closeReader();
      }
    };
  }

  /// The end that writes. Closing it is the end of the input for the reader.
  OutputStream output() {
    return new OutputStream() {
      @Override
      public void write(int value) throws IOException {
        put(new byte[] {(byte) value}, 0, 1);
      }

      @Override
      public void write(byte[] from, int offset, int length) throws IOException {
        put(from, offset, length);
      }

      @Override
      public void close() {
        closeWriter();
      }
    };
  }

  synchronized void closeWriter() {
    writerClosed = true;
    notifyAll();
  }

  synchronized void closeReader() {
    readerClosed = true;
    notifyAll();
  }

  private synchronized int take(byte[] to, int offset, int length) throws IOException {
    Objects.checkFromIndexSize(offset, length, to.length);
    if (length == 0) return 0;
    while (count == 0 && !writerClosed && !readerClosed) await();
    if (readerClosed) throw new IOException("Stream closed");
    if (count == 0) return -1;
    int taken = Math.min(length, Math.min(count, SIZE - start));
    System.arraycopy(bytes, start, to, offset, taken);
    start = (start + taken) % SIZE;
    count -= taken;
    notifyAll();
    return taken;
  }

  private synchronized void put(byte[] from, int offset, int length) throws IOException {
    Objects.checkFromIndexSize(offset, length, from.length);
    int next = offset;
    int left = length;
    while (left > 0) {
      while (count == SIZE && !writerClosed && !readerClosed) await();
      if (writerClosed || readerClosed) throw new IOException("Broken pipe");
      int end = (start + count) % SIZE;
      int given = Math.min(left, Math.min(SIZE - count, SIZE - end));
      System.arraycopy(from, next, bytes, end, given);
      count += given;
      next += given;
      left -= given;
      notifyAll();
    }
  }

  private void await() throws IOException {
    try {
      wait();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("interrupted", interrupted);
    }
  }
}
