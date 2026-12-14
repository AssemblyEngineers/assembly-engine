package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

/// Pins what a `BodyQueue` exists for: that the bytes the client delivered before a failure are
/// read before the failure is, whatever the order in which the reader comes to read them. A socket
/// shows this only when the failure lands in the microseconds after the bytes, so the deliveries
/// are made by hand.
class BodyQueueTest {
  @Test
  void bytesDeliveredBeforeAFailureAreReadBeforeTheFailure() throws Exception {
    BodyQueue queue = subscribed();
    queue.onNext(List.of(ByteBuffer.wrap("abc".getBytes(StandardCharsets.UTF_8))));
    queue.onError(new IOException("reset"));
    byte[] into = new byte[16];

    assertEquals(3, queue.read(into));
    assertThrows(IOException.class, () -> queue.read(into));
    assertEquals(-1, queue.read(into));
  }

  @Test
  void bytesDeliveredBeforeTheEndOfTheBodyAreReadBeforeTheEnd() throws Exception {
    BodyQueue queue = subscribed();
    queue.onNext(
        List.of(
            ByteBuffer.wrap("ab".getBytes(StandardCharsets.UTF_8)),
            ByteBuffer.wrap("c".getBytes(StandardCharsets.UTF_8))));
    queue.onComplete();
    byte[] into = new byte[16];

    assertEquals(2, queue.read(into));
    assertEquals(1, queue.read(into));
    assertEquals(-1, queue.read(into));
  }

  @Test
  void aReadTakesNoMoreThanTheRoomItIsGiven() throws Exception {
    BodyQueue queue = subscribed();
    queue.onNext(List.of(ByteBuffer.wrap("abcd".getBytes(StandardCharsets.UTF_8))));
    queue.onComplete();
    byte[] into = new byte[3];

    assertEquals(3, queue.read(into));
    assertEquals(1, queue.read(into));
    assertEquals(-1, queue.read(into));
  }

  /// A body subscribed to a subscription that takes the demand and does nothing else.
  private static BodyQueue subscribed() {
    var queue = new BodyQueue();
    queue.onSubscribe(
        new Flow.Subscription() {
          @Override
          public void request(long n) {}

          @Override
          public void cancel() {}
        });
    return queue;
  }
}
