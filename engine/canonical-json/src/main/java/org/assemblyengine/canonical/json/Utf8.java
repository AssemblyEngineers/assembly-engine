package org.assemblyengine.canonical.json;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/// Strict UTF-8 decoding: bytes that are not well-formed UTF-8 are refused, and no replacement
/// character takes their place.
public final class Utf8 {
  private Utf8() {}

  /// The text of the bytes.
  ///
  /// @throws CharacterCodingException when the bytes are not well-formed UTF-8
  public static String decode(byte[] bytes) throws CharacterCodingException {
    return decode(bytes, 0, bytes.length);
  }

  /// The text of a range of the bytes.
  ///
  /// @param offset the index of the range's first byte
  /// @param length the count of bytes in the range
  /// @throws CharacterCodingException when the range is not well-formed UTF-8
  public static String decode(byte[] bytes, int offset, int length)
      throws CharacterCodingException {
    Objects.checkFromIndexSize(offset, length, bytes.length);
    for (int index = offset; index < offset + length; index++) {
      if (bytes[index] < 0) {
        return decoder().decode(ByteBuffer.wrap(bytes, offset, length)).toString();
      }
    }

    // ASCII needs no intermediate UTF-16 buffer and is valid UTF-8 byte for byte.
    return new String(bytes, offset, length, StandardCharsets.UTF_8);
  }

  /// A fresh decoder that reports malformed and unmappable input instead of replacing it.
  static CharsetDecoder decoder() {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT);
  }
}
