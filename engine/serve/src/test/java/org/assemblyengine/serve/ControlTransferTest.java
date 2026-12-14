package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.junit.jupiter.api.Test;

/// Bounded control transfers preserve complete values and reject incomplete ones.
class ControlTransferTest {
  @Test
  void fragmentEndDoesNotOverflowAtRepresentableTextLengths() {
    assertEquals(2147483631, ControlTransfer.fragmentEnd(Integer.MAX_VALUE - 16, 2147418112));
    assertEquals(10, ControlTransfer.fragmentEnd(10, 0));
    assertEquals(65536, ControlTransfer.fragmentEnd(65536, 0));
    assertEquals(65536, ControlTransfer.fragmentEnd(65537, 0));
    assertEquals(65537, ControlTransfer.fragmentEnd(65537, 65536));
  }

  @Test
  void preservesLargeTextAndEveryValueAcrossBoundedFrames() throws IOException {
    String text = "é😀\\\"\n".repeat(100000);
    var value =
        new JsonObject(
            Map.of(
                "buffers",
                new JsonArray(
                    List.of(
                        new JsonString(text),
                        new JsonString("second buffer"),
                        new JsonInteger(Long.MIN_VALUE),
                        JsonBoolean.TRUE,
                        JsonNull.NULL)),
                "retained",
                new JsonObject(Map.of("text", new JsonString(text)))));
    var output = new ByteArrayOutputStream();
    new ControlTransfer.Writer(output).write(value);
    byte[] encoded = output.toByteArray();
    int position = 0;
    int frames = 0;
    while (position < encoded.length) {
      String remaining =
          new String(
              encoded,
              position,
              Math.min(100, encoded.length - position),
              StandardCharsets.US_ASCII);
      int headerEnd = remaining.indexOf("\r\n\r\n");
      String header = remaining.substring(0, headerEnd);
      int length = Integer.parseInt(header.substring(header.indexOf("Content-Length: ") + 16));
      assertTrue(length <= Frames.CONTROL_LIMIT);
      position += headerEnd + 4 + length;
      frames++;
    }
    assertTrue(frames > 10);
    assertEquals(
        new Frames.Control(value),
        Frames.read(new ByteArrayInputStream(encoded), 100).orElseThrow());
  }

  @Test
  void incompleteValueIsNeverReturnedAtCompletion() {
    String piece = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    String completion = "{\"count\":1,\"id\":0,\"version\":1}";
    assertThrows(IOException.class, () -> Frames.read(pipe(piece, completion), 100));
  }

  @Test
  void completeValueWithoutCompletionMarkerIsNeverReturned() {
    String start = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    String end = "{\"event\":\"end\",\"id\":0,\"ordinal\":1,\"version\":1}";
    assertThrows(IOException.class, () -> Frames.read(pipe(start, end), 100));
  }

  @Test
  void scalarRepresentationFailureIsDistinctFromInvalidTransfer() {
    assertThrows(
        ControlTransfer.ScalarTooLarge.class,
        () -> ControlTransfer.checkScalarLength(Integer.MAX_VALUE, 1));
    var invalid = assertThrows(IOException.class, () -> Frames.read(pipe("{}"), 100));
    assertTrue(!(invalid instanceof ControlTransfer.ScalarTooLarge));
  }

  @Test
  void duplicateCompletionCannotBecomeAnotherControl() throws IOException {
    String start = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    String end = "{\"event\":\"end\",\"id\":0,\"ordinal\":1,\"version\":1}";
    String completion = "{\"count\":2,\"id\":0,\"version\":1}";
    var input = pipe(start, end, completion, completion);
    assertEquals(
        new Frames.Control(new JsonObject(Map.of())), Frames.read(input, 100).orElseThrow());
    assertThrows(IOException.class, () -> Frames.read(input, 100));
  }

  @Test
  void rejectsInterruptedMixedOutOfOrderAndUnsupportedTransfers() {
    String first = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    for (String second :
        List.of(
            "{\"count\":1,\"id\":1,\"version\":1}",
            "{\"event\":\"end\",\"id\":0,\"ordinal\":2,\"version\":1}",
            "{\"count\":1,\"id\":0,\"version\":2}",
            "{\"count\":0,\"id\":0,\"version\":1}")) {
      assertThrows(IOException.class, () -> Frames.read(pipe(first, second), 100));
    }
    assertThrows(IOException.class, () -> Frames.read(pipe(first), 100));
  }

  @Test
  void acceptsAnExactlyBoundedEnvelopeAndRejectsOneByteOver() throws IOException {
    String start = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    String key = "{\"event\":\"key\",\"id\":0,\"ordinal\":1,\"version\":1}";
    String prefix = "{\"data\":\"";
    String suffix = "\",\"event\":\"text\",\"id\":0,\"ordinal\":2,\"version\":1}";
    String text =
        prefix + "x".repeat(Frames.CONTROL_LIMIT - prefix.length() - suffix.length()) + suffix;
    String endKey = "{\"event\":\"end\",\"id\":0,\"ordinal\":3,\"version\":1}";
    String scalar = "{\"data\":null,\"event\":\"scalar\",\"id\":0,\"ordinal\":4,\"version\":1}";
    String endObject = "{\"event\":\"end\",\"id\":0,\"ordinal\":5,\"version\":1}";
    String complete = "{\"count\":6,\"id\":0,\"version\":1}";
    var result =
        (Frames.Control)
            Frames.read(pipe(start, key, text, endKey, scalar, endObject, complete), 100)
                .orElseThrow();
    assertEquals(JsonNull.NULL, result.value().members().values().iterator().next());
    assertThrows(IOException.class, () -> Frames.read(pipe(start, key, text + " "), 100));
  }

  @Test
  void rejectsDuplicateAndMissingPiecesAndMalformedEvents() {
    String first = "{\"event\":\"object\",\"id\":0,\"ordinal\":0,\"version\":1}";
    for (String bad :
        List.of(
            first,
            "{\"event\":\"end\",\"id\":0,\"ordinal\":2,\"version\":1}",
            "{\"data\":1,\"event\":\"end\",\"id\":0,\"ordinal\":1,\"version\":1}",
            "{\"event\":\"text\",\"id\":0,\"ordinal\":1,\"version\":1}")) {
      assertThrows(IOException.class, () -> Frames.read(pipe(first, bad), 100));
    }
    assertThrows(
        IOException.class, () -> Frames.read(pipe("{\"count\":0,\"id\":0,\"version\":1}"), 100));
  }

  @Test
  void concurrentChannelSendsRemainWhole() throws Exception {
    var output = new ByteArrayOutputStream();
    var channel = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    var first = new JsonObject(Map.of("text", new JsonString("a".repeat(140000))));
    var second = new JsonObject(Map.of("text", new JsonString("b".repeat(140000))));
    try (var threads = Executors.newFixedThreadPool(2)) {
      var a =
          threads.submit(() -> {
            channel.accepted(first);
            return null;
          });
      var b =
          threads.submit(() -> {
            channel.accepted(second);
            return null;
          });
      a.get();
      b.get();
    }
    var input = new ByteArrayInputStream(output.toByteArray());
    var a = (Frames.Control) Frames.read(input, 100).orElseThrow();
    var b = (Frames.Control) Frames.read(input, 100).orElseThrow();
    assertTrue(!a.equals(b));
    assertEquals(
        java.util.Set.of(Controls.buffer(first), Controls.buffer(second)),
        java.util.Set.of(a.value(), b.value()));
  }

  @Test
  void aBlockedPipeDoesNotBlockAnotherPipe() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var blocked =
        new ByteArrayOutputStream() {
          @Override
          public synchronized void write(byte[] bytes, int offset, int length) {
            entered.countDown();
            try {
              release.await();
            } catch (InterruptedException failure) {
              Thread.currentThread().interrupt();
              throw new IllegalStateException(failure);
            }
            super.write(bytes, offset, length);
          }
        };
    var first = new ChildChannel(new ByteArrayInputStream(new byte[0]), blocked);
    var output = new ByteArrayOutputStream();
    var second = new ChildChannel(new ByteArrayInputStream(new byte[0]), output);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var stalled =
          threads.submit(() -> {
            first.unblocked();
            return null;
          });
      try {
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        var independent =
            threads.submit(() -> {
              second.unblocked();
              return null;
            });
        independent.get(5, TimeUnit.SECONDS);
        assertEquals(
            new Frames.Control(Controls.unblocked()),
            Frames.read(new ByteArrayInputStream(output.toByteArray()), 100).orElseThrow());
      } finally {
        release.countDown();
      }
      stalled.get();
    }
  }

  private static ByteArrayInputStream pipe(String... bodies) {
    var output = new ByteArrayOutputStream();
    for (String body : bodies) {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      output.writeBytes(
          ("Ae-Frame: control\r\nContent-Length: " + bytes.length + "\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      output.writeBytes(bytes);
    }
    return new ByteArrayInputStream(output.toByteArray());
  }
}
