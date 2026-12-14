package org.assemblyengine.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/// Tests full-text overlays, monotonic versions and session-wide resynchronization.
class OpenBuffersTest {
  @Test
  void rejectsStaleChangesWithoutAlteringTheCapturedInput() {
    var buffers = new OpenBuffers();
    assertTrue(buffers.open("a.ae", new OpenBuffers.Buffer(1, "old")));
    var captured = buffers.capture();

    assertFalse(buffers.open("a.ae", new OpenBuffers.Buffer(3, "duplicate")));
    assertFalse(buffers.change("a.ae", new OpenBuffers.Buffer(1, "stale")));
    assertFalse(buffers.change("missing.ae", new OpenBuffers.Buffer(2, "missing")));
    assertTrue(buffers.change("a.ae", new OpenBuffers.Buffer(2, "new")));

    assertEquals(Map.of("a.ae", new OpenBuffers.Buffer(1, "old")), captured);
    assertEquals(Map.of("a.ae", new OpenBuffers.Buffer(2, "new")), buffers.capture());
  }

  @Test
  void waitsForEveryOpenDocumentAndAllowsClosingOne() {
    var buffers = new OpenBuffers();
    buffers.open("a.ae", new OpenBuffers.Buffer(1, "a"));
    buffers.open("b.ae", new OpenBuffers.Buffer(5, "b"));
    buffers.resynchronize();

    assertFalse(buffers.change("a.ae", new OpenBuffers.Buffer(1, "stale")));
    assertTrue(buffers.awaitingResynchronization());
    assertTrue(buffers.change("a.ae", new OpenBuffers.Buffer(2, "fresh")));
    assertTrue(buffers.awaitingResynchronization());
    assertTrue(buffers.close("b.ae"));
    assertFalse(buffers.awaitingResynchronization());
    assertFalse(buffers.close("b.ae"));
  }
}
