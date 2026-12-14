package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/// Closing the queue seals its contents so the writer can drain them and exit.
class ClientQueueTest {
  @Test
  void additionsAndReplacementsCannotRefillAClosedQueue() throws InterruptedException {
    var queue = new ClientQueue();
    byte[] response = {1};
    byte[] status = {2};
    byte[] late = {3};
    queue.add(response);
    queue.replace(status, "status");
    queue.close();

    queue.add(late);
    queue.replace(late, "status");
    assertArrayEquals(response, queue.next().orElseThrow());
    queue.written();
    assertArrayEquals(status, queue.next().orElseThrow());
    queue.written();
    assertTrue(queue.next().isEmpty());

    queue.add(late);
    queue.replace(late, "status");
    assertEquals(0, queue.unread());
    queue.drained();
  }
}
