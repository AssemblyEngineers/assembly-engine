package org.assemblyengine.engine.core;

import java.util.HexFormat;

/// Text that UTF-8 can write and a person can read safely. A component's Java string can hold half
/// of a surrogate pair, as one cut in the middle of an emoji does, and no diagnostic, plan or
/// message of a protocol can carry it.
public final class ScalarText {
  private ScalarText() {}

  /// Whether every surrogate of the text has its other half.
  public static boolean isWhole(String text) {
    return text.codePoints().noneMatch(ScalarText::half);
  }

  /// The text with each unpaired surrogate replaced by U+FFFD, for a text a person reads, so that
  /// the rest of it still reaches them. A code point of the result stands for one of the text's.
  public static String replaced(String text) {
    var whole = new StringBuilder(text.length());
    text.codePoints().forEach(point -> whole.appendCodePoint(half(point) ? 0xFFFD : point));
    return whole.toString();
  }

  /// Escape controls before counting words or giving the text to a client.
  public static String printable(String text) {
    var out = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (escaped(c)) {
            out.append("\\u").append(HexFormat.of().toHexDigits(c));
          } else {
            out.append(c);
          }
        }
      }
    }
    return out.toString();
  }

  /// Escape controls and Unicode line and direction controls in untrusted terminal text.
  public static boolean escaped(int point) {
    return Character.isISOControl(point)
        || point == 0x061c
        || point == 0x200e
        || point == 0x200f
        || (point >= 0x2028 && point <= 0x202e)
        || (point >= 0x2066 && point <= 0x2069);
  }

  /// Whether a code point of a Java string is a surrogate, which only an unpaired one is.
  private static boolean half(int point) {
    return Character.getType(point) == Character.SURROGATE;
  }
}
