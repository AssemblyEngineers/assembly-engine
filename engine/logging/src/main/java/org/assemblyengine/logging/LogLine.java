package org.assemblyengine.logging;

import java.time.Instant;
import org.slf4j.event.Level;

/// One thing a program logged, before masking. The text holds the message and, on the lines below
/// it, the stack trace.
record LogLine(Instant time, Level level, String thread, String logger, String text) {
  /// The most characters of a text that are kept until it is masked. It bounds the memory a text
  /// takes and the time the masking needs, which is well under a second for a stack trace of this
  /// length.
  static final int LONGEST_TEXT = 256_000;

  // A stack trace of this length has several hundred frames.
  private static final int WRITTEN_LENGTH = 32_000;
  private static final int END_LENGTH = 8_000;
  private static final String CUT = "\n(some of this entry was left out here)";

  LogLine {
    if (text.length() > LONGEST_TEXT) text = text.substring(0, LONGEST_TEXT);
  }

  /// What the file gets of this line's text once it is masked. A long text loses its middle, since
  /// a stack trace says most in its first lines and in the last cause.
  ///
  /// Only masked text may be shortened this way. A cut before the masking could take a secret away
  /// from the word that announces it, or a server's name from its port, and neither would be
  /// recognized. For the same reason a text that reached the limit before it was masked loses its
  /// end as well.
  String shortened(String masked) {
    boolean whole = text.length() < LONGEST_TEXT;
    if (whole && masked.length() <= WRITTEN_LENGTH) return masked;
    int startLength = Math.min(masked.length(), WRITTEN_LENGTH - END_LENGTH);
    String start = masked.substring(0, startLength) + CUT;
    if (!whole) return start;
    int lineEnd = masked.indexOf('\n', masked.length() - END_LENGTH);
    return lineEnd < 0 ? start : start + masked.substring(lineEnd);
  }
}
