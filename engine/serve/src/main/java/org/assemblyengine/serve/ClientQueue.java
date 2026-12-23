package org.assemblyengine.serve;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/// The messages waiting to be written to the client, first to last, and the one being written.
///
/// A newer diagnostics notification of a document, `ae/status`, a preview of a tool session or the
/// progress of a job takes the place of the unsent one of the same key and goes to the end, where
/// [Coalescing] gives the key. A response, and any other message, stays where it was put. The queue
/// has no bound of its own: the front ends a session whose client has read nothing for a while when
/// the unread messages pass the bound, and a client that is still reading is never ended for its
/// size.
final class ClientQueue {
  /// A message for the client and the key it coalesces by, if it has one.
  private static final class Waiting {
    private final byte[] body;
    private final @Nullable String key;

    Waiting(byte[] body, @Nullable String key) {
      this.body = body;
      this.key = key;
    }
  }

  private final List<Waiting> waiting = new ArrayList<>();
  private long waitingBytes;
  // What remains unwritten of the message being written.
  private long writing;
  // How many parts of messages the client has read. A part read is progress, whatever its size.
  private long progress;
  private boolean stalled;
  private boolean closed;
  private boolean broken;

  /// Puts a message that no newer one replaces at the end.
  synchronized void add(byte[] body) {
    if (!closed) put(new Waiting(body, null));
  }

  /// Puts a message at the end, removing the unsent one of the same key.
  synchronized void replace(byte[] body, String key) {
    if (closed) return;
    for (int index = 0; index < waiting.size(); index++) {
      if (key.equals(waiting.get(index).key)) {
        waitingBytes -= waiting.remove(index).body.length;
        break;
      }
    }
    put(new Waiting(body, key));
  }

  private void put(Waiting message) {
    waiting.add(message);
    waitingBytes += message.body.length;
    notifyAll();
  }

  /// Takes the first message for writing, waiting while there is none, or empty once the queue is
  /// closed and holds nothing more.
  synchronized Optional<byte[]> next() throws InterruptedException {
    while (waiting.isEmpty() && !closed) {
      wait();
    }
    if (waiting.isEmpty()) {
      return Optional.empty();
    }
    Waiting first = waiting.removeFirst();
    waitingBytes -= first.body.length;
    writing = first.body.length;
    return Optional.of(first.body);
  }

  /// Counts part of the message being written as read by the client.
  synchronized void wrote(int count) {
    writing = Math.max(0, writing - count);
    progress++;
    stalled = false;
    notifyAll();
  }

  /// Marks the message being written as written whole.
  synchronized void written() {
    writing = 0;
    notifyAll();
  }

  /// How many parts the client has read, which changes whenever it reads.
  synchronized long progress() {
    return progress;
  }

  /// Marks the client as having read nothing since the given progress, if that is still so, and
  /// returns whether it is so.
  synchronized boolean stallSince(long since) {
    if (progress == since && (writing > 0 || !waiting.isEmpty())) {
      stalled = true;
      notifyAll();
    }
    return stalled;
  }

  /// Whether the client has read nothing for the stall time while something waited for it.
  synchronized boolean stalled() {
    return stalled;
  }

  /// The bytes the client has not read: what waits and what remains of the message being written.
  synchronized long unread() {
    return waitingBytes + writing;
  }

  /// Takes no more messages, and lets the writer end once it has written what waits.
  synchronized void close() {
    closed = true;
    notifyAll();
  }

  /// Waits until everything put here has been written, the client has stalled, or writing failed.
  synchronized void drained() throws InterruptedException {
    while ((writing > 0 || !waiting.isEmpty()) && !stalled && !broken) {
      wait();
    }
  }

  /// Marks writing as failed, so nothing waits for what will never be written.
  synchronized void broke() {
    broken = true;
    notifyAll();
  }

  /// The messages waiting, first to last, for a test to read.
  synchronized List<byte[]> waiting() {
    return waiting.stream().map(entry -> entry.body).toList();
  }
}
