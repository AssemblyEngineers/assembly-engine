package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.junit.jupiter.api.Test;

/// The frames of the pipe between the front and a child: messages and controls read back as they
/// were written, a response past the limit skipped once its id is read, and a malformed frame
/// refused.
class FramesTest {
  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void aMessageAndAControlAreReadBackAsTheyWereWrittenAndThenTheEnd() throws IOException {
    var pipe = new ByteArrayOutputStream();
    var control = new JsonObject(Map.of("kind", new JsonString("take")));

    Frames.writeMessage(pipe, bytes("{\"a\":1}"));
    Frames.writeControl(pipe, control);
    var input = new ByteArrayInputStream(pipe.toByteArray());

    var message = (Frames.Message) Frames.read(input, 100).orElseThrow();
    assertArrayEquals(bytes("{\"a\":1}"), message.body());
    assertEquals(new Frames.Control(control), Frames.read(input, 100).orElseThrow());
    assertEquals(Optional.empty(), Frames.read(input, 100));
  }

  @Test
  void aResponsePastTheLimitIsSkippedOnceItsIdIsReadWhateverKindTheIdIs() throws IOException {
    List<JsonValue> ids =
        List.of(
            new JsonInteger(17),
            new JsonString("a\\\"b,c"),
            new JsonString("x\\"),
            JsonNull.NULL,
            new JsonInteger(-3));
    // A string's id ends at its first quote that no backslash escapes, and a backslash escaped by
    // another escapes nothing after it.
    List<String> texts = List.of("17", "\"a\\\\\\\"b,c\"", "\"x\\\\\"", "null", "-3");
    var pipe = new ByteArrayOutputStream();
    for (String id : texts) {
      Frames.writeMessage(
          pipe,
          bytes("{\"id\":" + id + ",\"jsonrpc\":\"2.0\",\"result\":\"" + "x".repeat(50) + "\"}"));
    }
    Frames.writeMessage(pipe, bytes("{\"after\":true}"));
    var input = new ByteArrayInputStream(pipe.toByteArray());

    for (JsonValue id : ids) {
      assertEquals(new Frames.Oversized(id), Frames.read(input, 40).orElseThrow());
    }
    var after = (Frames.Message) Frames.read(input, 40).orElseThrow();
    assertArrayEquals(bytes("{\"after\":true}"), after.body());
  }

  @Test
  void aMessagePastTheLimitThatIsNoResponseIsReadWhole() throws IOException {
    var pipe = new ByteArrayOutputStream();
    byte[] notification =
        bytes("{\"jsonrpc\":\"2.0\",\"method\":\"m\",\"params\":\"" + "x".repeat(50) + "\"}");
    Frames.writeMessage(pipe, notification);

    var read =
        (Frames.Message)
            Frames.read(new ByteArrayInputStream(pipe.toByteArray()), 10).orElseThrow();

    assertArrayEquals(notification, read.body());
  }

  @Test
  void aResponseAtTheLimitIsReadWhole() throws IOException {
    var pipe = new ByteArrayOutputStream();
    byte[] response = bytes("{\"id\":1,\"jsonrpc\":\"2.0\",\"result\":null}");
    Frames.writeMessage(pipe, response);

    var read =
        Frames.read(new ByteArrayInputStream(pipe.toByteArray()), response.length).orElseThrow();

    assertTrue(read instanceof Frames.Message message && message.body().length == response.length);
  }

  @Test
  void aMalformedOrCutFrameIsAFailureOfTheOtherEnd() {
    List<String> malformed =
        List.of(
            "Content-Length: 2\r\n\r\n{}",
            "Ae-Frame: other\r\nContent-Length: 2\r\n\r\n{}",
            "Ae-Frame: message\r\nContent-Length: x\r\n\r\n{}",
            "Ae-Frame: message\r\nContent-Length: 2\r\nmore\r\n{}",
            "Ae-Frame: message\r\nContent-Length: 5\r\n\r\n{}",
            "Ae-Frame: control\r\nContent-Length: 2\r\n\r\n[]",
            "Ae-Frame: message\nContent-Length: 2\r\n\r\n{}");

    for (String frame : malformed) {
      assertThrows(
          IOException.class, () -> Frames.read(new ByteArrayInputStream(bytes(frame)), 100), frame);
    }
  }

  @Test
  void aHeaderLineIsRefusedOnceItPasses64BytesAndALengthNoLongHoldsIsAFailureOfTheFrame() {
    // A line that never ends is refused at its bound, not read on until the pipe ends.
    var endless = new ByteArrayInputStream(bytes("Ae-Frame: " + "m".repeat(100)));
    IOException line = assertThrows(IOException.class, () -> Frames.read(endless, 100));
    assertFalse(line instanceof EOFException, line.toString());

    // Nineteen digits pass a long's bound; the pump must see a failure of the frame, which ends
    // the child, not an exception that ends the front.
    var past = bytes("Ae-Frame: message\r\nContent-Length: 9999999999999999999\r\n\r\n");
    assertThrows(IOException.class, () -> Frames.read(new ByteArrayInputStream(past), 100));
  }
}
