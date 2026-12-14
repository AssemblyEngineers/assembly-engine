package org.assemblyengine.engine.language.syntax;

import java.util.Arrays;

/// Strict UTF-8 decoding as RFC 3629 defines it, which finds the first byte that does not belong to
/// a valid sequence. The JDK decoder reports a malformed input but not where the valid text ends,
/// so the sequences are checked here.
public final class Utf8 {
  private static final int CONTINUATION_MASK = 0xC0;
  private static final int CONTINUATION = 0x80;

  private Utf8() {}

  /// The result of decoding a file: all of its text, or the text before the first bad sequence.
  public sealed interface Decoded {
    /// The code points decoded.
    SourceText source();

    /// Valid UTF-8, all decoded.
    record Valid(SourceText source) implements Decoded {}

    /// UTF-8 that breaks right after the decoded text.
    record Invalid(SourceText source) implements Decoded {}
  }

  /// Decodes a file's bytes, stopping at the first sequence that is not valid UTF-8.
  public static Decoded decode(String path, byte[] bytes) {
    int[] out = new int[bytes.length];
    int count = 0;
    int at = 0;
    while (at < bytes.length) {
      int length = sequenceLength(bytes, at);
      if (length == 0) {
        return new Decoded.Invalid(new SourceText(path, Arrays.copyOf(out, count)));
      }
      out[count++] = codePoint(bytes, at, length);
      at += length;
    }

    return new Decoded.Valid(new SourceText(path, Arrays.copyOf(out, count)));
  }

  /// The length of the valid sequence at an offset, or 0 when there is none. The second byte's
  /// range is narrower after some lead bytes, which is what rejects overlong forms, surrogates and
  /// code points above U+10FFFF.
  private static int sequenceLength(byte[] bytes, int at) {
    int lead = bytes[at] & 0xFF;
    if (lead < 0x80) {
      return 1;
    }
    if (lead < 0xC2 || lead > 0xF4) {
      return 0;
    }
    int length = lead < 0xE0 ? 2 : lead < 0xF0 ? 3 : 4;

    if (at + length > bytes.length) {
      return 0;
    }
    int second = bytes[at + 1] & 0xFF;
    int low = lead == 0xE0 ? 0xA0 : lead == 0xF0 ? 0x90 : CONTINUATION;
    int high = lead == 0xED ? 0x9F : lead == 0xF4 ? 0x8F : 0xBF;
    if (second < low || second > high) {
      return 0;
    }

    for (int i = 2; i < length; i++) {
      if ((bytes[at + i] & CONTINUATION_MASK) != CONTINUATION) {
        return 0;
      }
    }

    return length;
  }

  /// The code point a valid sequence of a given length encodes.
  private static int codePoint(byte[] bytes, int at, int length) {
    int lead = bytes[at] & 0xFF;
    if (length == 1) {
      return lead;
    }
    int value = lead & (0xFF >> (length + 1));
    for (int i = 1; i < length; i++) {
      value = (value << 6) | (bytes[at + i] & 0x3F);
    }

    return value;
  }
}
