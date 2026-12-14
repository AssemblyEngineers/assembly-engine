package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/// Pins the round trips and refusals of the writer, the reader and the fingerprints over many
/// random values. The values come from seeded generators because no property-testing library is an
/// approved dependency, so a failing case is reproduced from the case number in its message.
class CanonicalJsonPropertiesTest {
  private static final int CASES = 3000;
  private static final int LEVELS = 4;
  private static final long SEED = 1000;
  private static final byte[] BYTE_ORDER_MARK = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
  private static final String JSON_ALPHABET = "[]{}\":,0123456789-+.eE \\nrtufals/\n";
  private static final int ARBITRARY_LENGTH = 24;
  private static final int BYTE_VALUES = 256;

  // The canonical bytes of a value are accepted and read back as that value.
  @Test
  void canonicalBytesReadBackAsTheirValue() {
    for (int i = 0; i < CASES; i++) {
      JsonValue value = new ValueGenerator(SEED + i).value(LEVELS);
      byte[] bytes = CanonicalJson.write(value);

      ReadResult result = CanonicalJson.read(bytes);

      assertEquals(new ReadResult.Accepted(value), result, "case " + i);
    }
  }

  // The order members were given in does not change the bytes.
  @Test
  void objectBytesDoNotDependOnTheOrderMembersWereGiven() {
    for (int i = 0; i < CASES; i++) {
      JsonObject object = new ValueGenerator(SEED + i).object(LEVELS);
      var reversed = new ArrayList<>(object.members().entrySet());
      Collections.reverse(reversed);
      var reversedMembers = new LinkedHashMap<String, JsonValue>();
      for (Map.Entry<String, JsonValue> member : reversed) {
        reversedMembers.put(member.getKey(), member.getValue());
      }

      byte[] given = CanonicalJson.write(object);
      byte[] other = CanonicalJson.write(new JsonObject(reversedMembers));

      assertArrayEquals(given, other, "case " + i);
    }
  }

  // Members are written in ascending order of their keys' UTF-8 bytes. The expected
  // bytes are built here from a sort by those bytes, with keys that need no escape.
  @Test
  void membersAreWrittenInTheOrderOfTheirKeysUtf8Bytes() {
    for (int i = 0; i < CASES; i++) {
      var generator = new ValueGenerator(SEED + i);
      var numbers = new LinkedHashMap<String, Integer>();
      var members = new LinkedHashMap<String, JsonValue>();
      int count = generator.nextInt(8);
      for (int m = 0; m < count; m++) {
        String key = generator.plainText();
        numbers.put(key, m);
        members.put(key, new JsonInteger(m));
      }

      List<String> keys = new ArrayList<>(numbers.keySet());
      keys.sort((a, b) -> Arrays.compareUnsigned(utf8(a), utf8(b)));

      var expected = new StringBuilder("{");
      String separator = "";
      for (String key : keys) {
        expected.append(separator).append('"').append(key).append("\":").append(numbers.get(key));
        separator = ",";
      }
      expected.append('}');

      byte[] written = CanonicalJson.write(new JsonObject(members));

      assertArrayEquals(utf8(expected.toString()), written, "case " + i);
    }
  }

  // Every code point is written as the table gives or as itself in UTF-8.
  @Test
  void stringsAreWrittenByTheEscapeTable() {
    for (int i = 0; i < CASES; i++) {
      String text = new ValueGenerator(SEED + i).text();
      var expected = new StringBuilder("\"");
      text.codePoints().forEach(codePoint -> expected.append(escaped(codePoint)));
      expected.append('"');

      byte[] written = CanonicalJson.write(new JsonString(text));

      assertArrayEquals(utf8(expected.toString()), written, "case " + i);
    }
  }

  // Bytes of a container with a space, a line feed, a byte order mark, a second copy or only a
  // start of it are not canonical.
  @Test
  void containerBytesWithLayoutAddedOrCutAreRefused() {
    for (int i = 0; i < CASES; i++) {
      var generator = new ValueGenerator(SEED + i);
      byte[] bytes = CanonicalJson.write(generator.container(LEVELS));
      int cut = generator.nextInt(bytes.length);

      assertRefused(concat(utf8(" "), bytes), "leading space, case " + i);
      assertRefused(concat(bytes, utf8("\n")), "final newline, case " + i);
      assertRefused(concat(BYTE_ORDER_MARK, bytes), "byte order mark, case " + i);
      assertRefused(concat(bytes, bytes), "two values, case " + i);
      assertRefused(
          concat(Arrays.copyOf(bytes, 1), utf8(" "), Arrays.copyOfRange(bytes, 1, bytes.length)),
          "space after the opening bracket, case " + i);
      assertRefused(Arrays.copyOf(bytes, cut), "cut at " + cut + ", case " + i);
    }
  }

  // After a random edit, the reader still accepts only canonical bytes of the
  // value it returns, and a changed byte string never reads back as the value it came from.
  @Test
  void editedBytesAreRefusedOrAreTheCanonicalBytesOfADifferentValue() {
    int refused = 0;
    for (int i = 0; i < CASES; i++) {
      var generator = new ValueGenerator(SEED + i);
      JsonValue value = generator.value(LEVELS);
      byte[] bytes = CanonicalJson.write(value);
      byte[] edited = edit(bytes, generator);

      ReadResult result = CanonicalJson.read(edited);

      if (result instanceof ReadResult.Accepted accepted) {
        assertArrayEquals(edited, CanonicalJson.write(accepted.value()), "case " + i);
        if (!Arrays.equals(bytes, edited)) {
          assertNotEquals(value, accepted.value(), "case " + i);
        }
      } else {
        refused++;
      }
    }

    assertTrue(refused > CASES / 4, "the edits should be refused often, " + refused + " were");
  }

  // Any byte string at all is answered, and when it is accepted it is the
  // canonical bytes of the value returned.
  @Test
  void anyByteStringIsAnsweredAndAcceptedOnesAreCanonical() {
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

      ReadResult result = CanonicalJson.read(bytes);

      if (result instanceof ReadResult.Accepted ok) {
        accepted++;
        assertArrayEquals(bytes, CanonicalJson.write(ok.value()), "case " + i);
      }
    }

    assertTrue(accepted > 0, "some of the byte strings should be canonical");
  }

  // A value's fingerprint is its canonical bytes' fingerprint,
  // reads back, and differs for values with different canonical bytes.
  @Test
  void fingerprintsFollowTheCanonicalBytes() {
    for (int i = 0; i < CASES; i++) {
      JsonValue value = new ValueGenerator(SEED + i).value(LEVELS);
      JsonValue other = new ValueGenerator(SEED + i + CASES).value(LEVELS);

      Fingerprint fingerprint = Fingerprint.of(value);

      assertEquals(Fingerprint.of(CanonicalJson.write(value)), fingerprint, "case " + i);
      assertEquals(Optional.of(fingerprint), Fingerprint.parse(fingerprint.text()), "case " + i);
      if (!Arrays.equals(CanonicalJson.write(value), CanonicalJson.write(other))) {
        assertNotEquals(fingerprint, Fingerprint.of(other), "case " + i);
      }
    }
  }

  private static void assertRefused(byte[] bytes, String message) {
    assertInstanceOf(ReadResult.Refused.class, CanonicalJson.read(bytes), message);
  }

  // One random edit: a flipped bit, a deleted byte, or an inserted byte.
  private static byte[] edit(byte[] bytes, ValueGenerator generator) {
    if (bytes.length == 0) {
      return bytes;
    }
    int at = generator.nextInt(bytes.length);
    byte[] edited = bytes.clone();
    switch (generator.nextInt(3)) {
      case 0 -> edited[at] ^= (byte) (1 << generator.nextInt(8));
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

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  // The escape table, worked out here from the table and not from the writer.
  private static String escaped(int codePoint) {
    return switch (codePoint) {
      case '"' -> "\\\"";
      case '\\' -> "\\\\";
      case '\b' -> "\\b";
      case '\t' -> "\\t";
      case '\n' -> "\\n";
      case '\f' -> "\\f";
      case '\r' -> "\\r";
      default ->
          codePoint < ' '
              ? "\\u00" + (codePoint < 0x10 ? "0" : "") + Integer.toHexString(codePoint)
              : Character.toString(codePoint);
    };
  }
}
