package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins that the token reader accepts exactly the bytes the reader accepts and reads the same value
/// from them, over the many seeded values and edits the property tests of the reader use, and gives
/// the tokens in the order of the document. The conformance tests run the contract's fixtures
/// through it as well.
class CanonicalStreamTest {
  private static final int CASES = 3000;
  private static final int LEVELS = 4;
  private static final long SEED = 1000;
  private static final String JSON_ALPHABET = "[]{}\":,0123456789-+.eE \\nrtufals/\n";
  private static final int ARBITRARY_LENGTH = 24;
  private static final int BYTE_VALUES = 256;
  private static final int BITS = 8;

  @Test
  void boundsBothUtf8AndTokenReadsToTheSelectedRange() throws CanonicalStream.NotCanonical {
    byte[] framed = {(byte) 0xff, '1', '2', (byte) 0xff};
    var number = CanonicalJson.stream(framed, 1, 1);

    assertEquals(CanonicalStream.Token.INTEGER, number.next());
    assertEquals(1, number.integer());
    assertEquals(CanonicalStream.Token.END, number.next());
    for (String whole : List.of("[1]", "true", "\"text\"", "\"\\u0000\"")) {
      for (int length = 0; length < whole.length(); length++) {
        var prefix = CanonicalJson.stream(bytesOf(whole), 0, length);
        assertThrows(
            CanonicalStream.NotCanonical.class,
            () -> {
              prefix.next();
              prefix.value();
            });
      }
    }
  }

  @Test
  void givesTheTokensOfADocumentInOrder() throws CanonicalStream.NotCanonical {
    byte[] bytes = bytesOf("{\"a\":[1,-20,true,false,null],\"b\":\"x\\n\",\"c\":{}}");
    CanonicalStream stream = CanonicalJson.stream(bytes);

    var seen = new ArrayList<String>();
    for (var token = stream.next(); token != CanonicalStream.Token.END; token = stream.next()) {
      boolean text = token == CanonicalStream.Token.KEY || token == CanonicalStream.Token.STRING;
      if (text) {
        seen.add(token + " " + stream.string());
      } else if (token == CanonicalStream.Token.INTEGER) {
        seen.add(token + " " + stream.integer());
      } else {
        seen.add(token.toString());
      }
    }

    assertEquals(
        List.of(
            "START_OBJECT",
            "KEY a",
            "START_ARRAY",
            "INTEGER 1",
            "INTEGER -20",
            "TRUE",
            "FALSE",
            "NULL",
            "END_ARRAY",
            "KEY b",
            "STRING x\n",
            "KEY c",
            "START_OBJECT",
            "END_OBJECT",
            "END_OBJECT"),
        seen);
  }

  @Test
  void readsTheValueOfAnElementWithoutReadingTheRest() throws CanonicalStream.NotCanonical {
    CanonicalStream stream = CanonicalJson.stream(bytesOf("[[1,{\"k\":\"v\"}],[2]]"));

    assertEquals(CanonicalStream.Token.START_ARRAY, stream.next());
    assertEquals(CanonicalStream.Token.START_ARRAY, stream.next());
    JsonValue first = stream.value();
    assertEquals(CanonicalStream.Token.START_ARRAY, stream.next());
    JsonValue second = stream.value();
    assertEquals(CanonicalStream.Token.END_ARRAY, stream.next());
    assertEquals(CanonicalStream.Token.END, stream.next());

    assertEquals(CanonicalJson.read(bytesOf("[1,{\"k\":\"v\"}]")), accepted(first));
    assertEquals(CanonicalJson.read(bytesOf("[2]")), accepted(second));
  }

  @Test
  void refusesAtTheTokenThatBreaksTheFormAndNotBefore() throws CanonicalStream.NotCanonical {
    CanonicalStream stream = CanonicalJson.stream(bytesOf("[1, 2]"));

    assertEquals(CanonicalStream.Token.START_ARRAY, stream.next());
    assertEquals(CanonicalStream.Token.INTEGER, stream.next());
    assertThrows(CanonicalStream.NotCanonical.class, stream::next);
  }

  @Test
  void refusesBytesAfterTheValueOnlyWhenAskedForTheEnd() throws CanonicalStream.NotCanonical {
    CanonicalStream stream = CanonicalJson.stream(bytesOf("[]\n"));

    assertEquals(CanonicalStream.Token.START_ARRAY, stream.next());
    assertEquals(CanonicalStream.Token.END_ARRAY, stream.next());
    assertThrows(CanonicalStream.NotCanonical.class, stream::next);
  }

  @Test
  void refusesBytesThatAreNotWellFormedUtf8WhenItIsOpened() {
    byte[] overlong = {'"', (byte) 0xC0, (byte) 0x80, '"'};
    byte[] cutOff = {'"', (byte) 0xE2, (byte) 0x82};

    assertThrows(CanonicalStream.NotCanonical.class, () -> CanonicalJson.stream(overlong));
    assertThrows(CanonicalStream.NotCanonical.class, () -> CanonicalJson.stream(cutOff));
  }

  @Test
  void acceptsNestingFiveHundredTwelveDeepAndRefusesOneMoreWithoutOverflowingTheStack() {
    assertEquals(Optional.of(512), depthOf("[".repeat(512) + "]".repeat(512)));
    assertEquals(Optional.empty(), depthOf("[".repeat(513) + "]".repeat(513)));
    assertEquals(Optional.empty(), depthOf("[".repeat(1_000_000)));
  }

  // The canonical bytes of any value are accepted and read back as it.
  @Test
  void readsTheValueOfAnyCanonicalBytes() {
    for (int i = 0; i < CASES; i++) {
      JsonValue value = new ValueGenerator(SEED + i).value(LEVELS);

      Optional<JsonValue> read = streamed(CanonicalJson.write(value));

      assertEquals(Optional.of(value), read, "case " + i);
    }
  }

  // After a random edit, the token reader accepts the bytes exactly when the
  // reader does, and then reads the same value.
  @Test
  void answersEditedBytesAsTheReaderDoes() {
    int refused = 0;
    for (int i = 0; i < CASES; i++) {
      var generator = new ValueGenerator(SEED + i);
      byte[] edited = edit(CanonicalJson.write(generator.value(LEVELS)), generator);

      Optional<JsonValue> read = streamed(edited);

      assertEquals(valueOf(CanonicalJson.read(edited)), read, "case " + i);
      refused += read.isEmpty() ? 1 : 0;
    }

    assertTrue(refused > CASES / 4, "the edits should be refused often, " + refused + " were");
  }

  // Any byte string at all is answered as the reader answers it.
  @Test
  void answersAnyByteStringAsTheReaderDoes() {
    int accepted = 0;
    for (int i = 0; i < CASES; i++) {
      var generator = new ValueGenerator(SEED + i);
      byte[] bytes = new byte[generator.nextInt(ARBITRARY_LENGTH)];
      for (int b = 0; b < bytes.length; b++) {
        boolean json = generator.nextInt(4) != 0;
        bytes[b] =
            json
                ? (byte) JSON_ALPHABET.charAt(generator.nextInt(JSON_ALPHABET.length()))
                : (byte) generator.nextInt(BYTE_VALUES);
      }

      Optional<JsonValue> read = streamed(bytes);

      assertEquals(valueOf(CanonicalJson.read(bytes)), read, "case " + i);
      accepted += read.isPresent() ? 1 : 0;
    }

    assertTrue(accepted > 0, "some of the byte strings should be canonical");
  }

  // The spellings the writer never gives, which the reader refuses.
  @Test
  void refusesTheSpellingsTheWriterNeverGives() {
    for (String text :
        List.of(
            "-0",
            "01",
            "1.0",
            "1e2",
            "+1",
            "\"\\u0041\"",
            "\"\\u000A\"",
            "\"\\u001F\"",
            "\"\\u001f\"",
            "\"\\u0020\"",
            "\"\\/\"",
            "\"\\ud83d\\ude00\"",
            "\"\\u00e9\"",
            "{\"b\":1,\"a\":2}",
            "{\"a\":1,\"a\":2}")) {
      assertEquals(valueOf(CanonicalJson.read(bytesOf(text))), streamed(bytesOf(text)), text);
    }
    assertEquals(Optional.of(new JsonString("\u001f")), streamed(bytesOf("\"\\u001f\"")));
    assertEquals(Optional.empty(), streamed(bytesOf("\"\\u001F\"")));
    assertEquals(Optional.empty(), streamed(bytesOf("\"\\u000a\"")));
    assertEquals(Optional.empty(), streamed(bytesOf("\"\\u0020\"")));
    assertEquals(Optional.empty(), streamed(bytesOf("-0")));
  }

  // The value the token reader reads from bytes, or empty when it refuses them anywhere.
  private static Optional<JsonValue> streamed(byte[] bytes) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytes);
      stream.next();
      JsonValue value = stream.value();
      return stream.next() == CanonicalStream.Token.END ? Optional.of(value) : Optional.empty();
    } catch (CanonicalStream.NotCanonical e) {
      return Optional.empty();
    }
  }

  // How deep the containers of the text are, or empty when the token reader refuses it.
  private static Optional<Integer> depthOf(String text) {
    try {
      CanonicalStream stream = CanonicalJson.stream(bytesOf(text));
      int depth = 0;
      int deepest = 0;
      for (var token = stream.next(); token != CanonicalStream.Token.END; token = stream.next()) {
        depth += token == CanonicalStream.Token.START_ARRAY ? 1 : 0;
        depth -= token == CanonicalStream.Token.END_ARRAY ? 1 : 0;
        deepest = Math.max(deepest, depth);
      }
      return Optional.of(deepest);
    } catch (CanonicalStream.NotCanonical e) {
      return Optional.empty();
    }
  }

  private static Optional<JsonValue> valueOf(ReadResult result) {
    return result instanceof ReadResult.Accepted accepted
        ? Optional.of(accepted.value())
        : Optional.empty();
  }

  private static ReadResult accepted(JsonValue value) {
    return new ReadResult.Accepted(value);
  }

  // One random edit: a flipped bit, a deleted byte, or an inserted byte.
  private static byte[] edit(byte[] bytes, ValueGenerator generator) {
    int at = generator.nextInt(bytes.length);
    byte[] edited = bytes.clone();
    switch (generator.nextInt(3)) {
      case 0 -> edited[at] ^= (byte) (1 << generator.nextInt(BITS));
      case 1 ->
          edited =
              concat(Arrays.copyOf(bytes, at), Arrays.copyOfRange(bytes, at + 1, bytes.length));
      default ->
          edited =
              concat(
                  Arrays.copyOf(bytes, at),
                  new byte[] {(byte) generator.nextInt(BYTE_VALUES)},
                  Arrays.copyOfRange(bytes, at, bytes.length));
    }
    return edited;
  }

  private static byte[] concat(byte[]... parts) {
    int length = 0;
    for (byte[] part : parts) {
      length += part.length;
    }
    byte[] joined = new byte[length];
    int at = 0;
    for (byte[] part : parts) {
      System.arraycopy(part, 0, joined, at, part.length);
      at += part.length;
    }
    return joined;
  }

  private static byte[] bytesOf(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
