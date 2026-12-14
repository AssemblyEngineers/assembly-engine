package org.assemblyengine.serve;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Optional;

/// Writes the client queue to standard output, one message at a time, in parts small enough that a
/// client reading slowly still counts as reading. Before each part it asks the front to check later
/// whether the client has read anything since.
final class ClientWriter implements Runnable {
  private static final int PART = 64 * 1024;

  private final ClientQueue queue;
  private final ClientProtocol protocol;
  private final OutputStream output;
  private final Router router;

  /// A writer of the queue to `output`, which tells `router` of each part it writes.
  ClientWriter(ClientQueue queue, ClientProtocol protocol, OutputStream output, Router router) {
    this.queue = queue;
    this.protocol = protocol;
    this.output = output;
    this.router = router;
  }

  @Override
  public void run() {
    var parts = new Parts();
    try {
      for (Optional<byte[]> next = queue.next(); next.isPresent(); next = queue.next()) {
        protocol.write(parts, next.orElseThrow());
        queue.written();
      }
    } catch (IOException failure) {
      queue.broke();
      router.failed(failure);
    } catch (InterruptedException _) {
      queue.broke();
      Thread.currentThread().interrupt();
    }
  }

  /// The client's stream, written in parts with the progress of each counted.
  private final class Parts extends OutputStream {
    @Override
    public void write(int value) throws IOException {
      router.writing(queue.progress());
      output.write(value);
      queue.wrote(1);
    }

    @Override
    public void write(byte[] bytes, int offset, int length) throws IOException {
      for (int done = 0; done < length; done += PART) {
        int part = Math.min(PART, length - done);
        router.writing(queue.progress());
        output.write(bytes, offset + done, part);
        queue.wrote(part);
      }
    }

    @Override
    public void flush() throws IOException {
      router.writing(queue.progress());
      output.flush();
      queue.wrote(0);
    }
  }
}
