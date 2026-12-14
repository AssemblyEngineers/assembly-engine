package org.assemblyengine.canonical.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/// Pins the strict decoding: well-formed UTF-8 decodes, and anything else is refused and never
/// replaced.
class Utf8Test {
  private static final byte[] TRUNCATED_TWO_BYTE_SEQUENCE = {'a', (byte) 0xC3};
  private static final byte[] ENCODED_SURROGATE = {(byte) 0xED, (byte) 0xA0, (byte) 0x80};
  private static final byte[] OVERLONG_SLASH = {(byte) 0xC0, (byte) 0xAF};

  @Test
  void decodesBytesOfEveryWidth() throws CharacterCodingException {
    String text = "aé｡😀";

    assertEquals(text, Utf8.decode(text.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void decodesOnlyTheRangeGiven() throws CharacterCodingException {
    byte[] bytes = "xxyzéxx".getBytes(StandardCharsets.UTF_8);

    assertEquals("yzé", Utf8.decode(bytes, 2, 4));
  }

  @Test
  void decodesAsciiAndEmptyRanges() throws CharacterCodingException {
    byte[] bytes = {(byte) 0xC3, 'a', 'b', (byte) 0xC3};

    assertEquals("", Utf8.decode(bytes, 2, 0));
    assertEquals("ab", Utf8.decode(bytes, 1, 2));
    assertEquals("abc", Utf8.decode(new byte[] {'a', 'b', 'c'}));
  }

  @Test
  void refusesRangesOutsideTheBytes() {
    byte[] bytes = {'a', 'b'};

    assertThrows(IndexOutOfBoundsException.class, () -> Utf8.decode(bytes, -1, 1));
    assertThrows(IndexOutOfBoundsException.class, () -> Utf8.decode(bytes, 1, -1));
    assertThrows(IndexOutOfBoundsException.class, () -> Utf8.decode(bytes, 1, 2));
    assertThrows(IndexOutOfBoundsException.class, () -> Utf8.decode(bytes, Integer.MAX_VALUE, 1));
  }

  @Test
  void refusesBytesThatAreNotWellFormed() {
    assertThrows(CharacterCodingException.class, () -> Utf8.decode(TRUNCATED_TWO_BYTE_SEQUENCE));
    assertThrows(CharacterCodingException.class, () -> Utf8.decode(ENCODED_SURROGATE));
    assertThrows(CharacterCodingException.class, () -> Utf8.decode(OVERLONG_SLASH));
  }

  @Test
  void refusesAMalformedByteInsideTheRangeButNotOutsideIt() throws CharacterCodingException {
    byte[] bytes = {(byte) 0xC3, 'a', 'b', (byte) 0xC3};

    assertEquals("ab", Utf8.decode(bytes, 1, 2));
    assertThrows(CharacterCodingException.class, () -> Utf8.decode(bytes, 1, 3));
  }
}
