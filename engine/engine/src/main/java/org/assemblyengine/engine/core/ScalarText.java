package org.assemblyengine.engine.core;

/// Text that UTF-8 can write. A component's Java string can hold half of a surrogate pair, as one
/// cut in the middle of an emoji does, and no diagnostic, plan or message of a protocol can carry
/// it.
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

  /// Whether a code point of a Java string is a surrogate, which only an unpaired one is.
  private static boolean half(int point) {
    return Character.getType(point) == Character.SURROGATE;
  }
}
