package org.assemblyengine.engine.store;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.LinkedBlockingQueue;
import org.jspecify.annotations.Nullable;

/// The body of an answer, read from the client one list of buffers at a time, with the failure that
/// ended it kept after the bytes that came before it. The client's own input stream gives a failure
/// ahead of bytes it received and the reader has not yet read, so a connection that resets just
/// after a mod wrote its last bytes would lose them, and a reader that must tell a body that ended
/// after a line from one that went on could not.
///
/// Only the reader asks the client for the next list, and only when it has used the last, so the
/// client holds no more of a body than one list that the reader has not asked for.
final class BodyQueue implements HttpResponse.BodySubscriber<BodyQueue> {
  /// The buffers of one delivery.
  private record Buffers(List<ByteBuffer> list) {}

  /// The end of a body that completed.
  private record Complete() {}

  // What the client delivered and the reader has not taken: a list of buffers, the failure that
  // ended the body, or Complete.
  private final BlockingQueue<Object> arrived = new LinkedBlockingQueue<>();
  private final CompletableFuture<BodyQueue> ready = new CompletableFuture<>();
  private volatile Flow.@Nullable Subscription subscription;
  // The rest below is the reader's alone.
  private final ArrayDeque<ByteBuffer> held = new ArrayDeque<>();
  private boolean asked;
  private boolean over;

  @Override
  public void onSubscribe(Flow.Subscription given) {
    subscription = given;
    ready.complete(this);
  }

  @Override
  public void onNext(List<ByteBuffer> item) {
    arrived.add(new Buffers(List.copyOf(item)));
  }

  @Override
  public void onError(Throwable failure) {
    arrived.add(failure);
  }

  @Override
  public void onComplete() {
    arrived.add(new Complete());
  }

  @Override
  public CompletionStage<BodyQueue> getBody() {
    return ready;
  }

  /// Reads up to the size of `into` bytes of the body and says how many, or -1 when the body has
  /// ended. Waits for the next bytes to come.
  ///
  /// @throws IOException when the connection failed, after the bytes that came before the failure
  ///   were all read
  /// @throws InterruptedException when the reading thread is interrupted
  int read(byte[] into) throws IOException, InterruptedException {
    while (true) {
      ByteBuffer front = held.peek();
      if (front != null && front.hasRemaining()) {
        int count = Math.min(into.length, front.remaining());
        front.get(into, 0, count);
        return count;
      }
      if (front != null) {
        held.poll();
        continue;
      }
      if (over) {
        return -1;
      }
      next();
    }
  }

  /// Asks the client for the next list, if it has not been asked, and waits for it.
  private void next() throws IOException, InterruptedException {
    Flow.Subscription given = subscription;
    if (given == null) {
      throw new IllegalStateException("the body is read before it is subscribed");
    }
    if (!asked) {
      given.request(1);
      asked = true;
    }

    Object came = arrived.take();
    if (came instanceof Throwable failure) {
      over = true;
      throw failure instanceof IOException io ? io : new IOException(failure);
    }
    if (came instanceof Complete) {
      over = true;
      return;
    }

    asked = false;
    if (came instanceof Buffers buffers) {
      held.addAll(buffers.list());
    }
  }
}
