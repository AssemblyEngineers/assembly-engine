package org.assemblyengine.cli;

import java.util.HexFormat;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;

/// The text lines a command prints: a finding line, and a fault line.
///
/// ```text
/// finding-line = code " " kind [ " at " place ] ": " message LF
/// fault-line   = ( "engine fault " invariant / "io failure " path ) ": " message LF
/// ```
///
/// The kind is the finding's cause. The line does not repeat the name a [Finding.Named] carries,
/// since its message already holds it. The place is `path:line:column`, or the path alone for a
/// whole file. The line feed is written by whoever prints the line. A name or a path can hold a
/// file name, so each control character in the message and the path is written as an escape: it can
/// neither end the line nor reach the terminal as a command.
final class Lines {
  private Lines() {}

  /// A finding as a line, without its line feed.
  static String finding(Finding finding) {
    String place =
        switch (finding.place()) {
          case Place.None _ -> "";
          case Place.WholeFile file -> " at " + printable(file.path());
          case Place.Position at ->
              " at " + printable(at.path()) + ":" + at.line() + ":" + at.column();
        };
    return finding.code().text()
        + " "
        + finding.cause().text()
        + place
        + ": "
        + printable(finding.message());
  }

  /// The text with each control character written as `\n`, `\r`, `\t` or, for any other, a
  /// backslash, a `u` and four hex digits.
  static String printable(String text) {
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
  static boolean escaped(int point) {
    return Character.isISOControl(point)
        || point == 0x061c
        || point == 0x200e
        || point == 0x200f
        || (point >= 0x2028 && point <= 0x202e)
        || (point >= 0x2066 && point <= 0x2069);
  }

  /// A fault as a line, without its line feed.
  static String fault(Event.Fault fault) {
    return switch (fault) {
      case Event.Fault.Engine engine ->
          "engine fault " + engine.invariant() + ": " + printable(engine.message());
      case Event.Fault.Io io ->
          "io failure " + printable(io.path()) + ": " + printable(io.message());
    };
  }
}
