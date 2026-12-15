package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assemblyengine.extension.api.Name;

/// One member assignment for the element of a tool session. Supply the value as it appears in a
/// design file.
///
/// Use [#word(Name, Name)] for a choice or element name, [#words(Name, List)] for a list of names
/// and [#string(Name, String)] for text. The constructor takes the value's written form for other
/// types such as a number, box or list of records.
///
/// @param member the member to set
/// @param text the value in design file syntax, without the member name or equals sign
public record Edit(Name member, String text) {
  /// Holds a value for the engine to parse and check against the member declaration.
  ///
  /// @throws NullPointerException when a part is null
  public Edit {
    Objects.requireNonNull(member, "an edit needs its member");
    Objects.requireNonNull(text, "an edit needs its text");
  }

  /// Sets a member to one word.
  ///
  /// @param member the member to set
  /// @param word the word, such as a choice or the name of an element
  /// @return an assignment with an unquoted value
  /// @throws NullPointerException when an argument is null
  public static Edit word(Name member, Name word) {
    Objects.requireNonNull(word, "an edit needs its word");
    return new Edit(member, word.text());
  }

  /// Sets a member to a list of words in the given order.
  ///
  /// @param member the member to set
  /// @param words the words, in order
  /// @return an assignment with a bracketed list of unquoted values, including `[]` for an empty
  ///   list
  /// @throws NullPointerException when an argument is null or the list holds null
  public static Edit words(Name member, List<Name> words) {
    Objects.requireNonNull(words, "an edit needs its words");
    String items =
        words.stream()
            .map(word -> Objects.requireNonNull(word, "an edit needs each word").text())
            .collect(Collectors.joining(", "));
    return new Edit(member, "[" + items + "]");
  }

  /// Sets a member to a quoted string, escaping any backslashes and quotes in its contents.
  ///
  /// @param member the member to set
  /// @param text the original characters before escaping
  /// @return an assignment with a valid design file string literal
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalArgumentException when the text contains control characters, unpaired
  ///   surrogates, U+FFFE or U+FFFF
  public static Edit string(Name member, String text) {
    Objects.requireNonNull(text, "an edit needs its text");
    var spelling = new StringBuilder("\"");
    text.codePoints()
        .forEach(codePoint -> {
          if (codePoint == '"' || codePoint == '\\') {
            spelling.append('\\');
          } else if (!isStringChar(codePoint)) {
            throw new IllegalArgumentException("a string cannot hold the code point " + codePoint);
          }
          spelling.appendCodePoint(codePoint);
        });
    return new Edit(member, spelling.append('"').toString());
  }

  /// Whether a design file's string holds the code point as it is, which is every printable
  /// character but the quote and the backslash.
  private static boolean isStringChar(int codePoint) {
    return (codePoint >= 0x20 && codePoint <= 0x7E)
        || (codePoint >= 0xA0 && codePoint <= 0xD7FF)
        || (codePoint >= 0xE000 && codePoint <= 0xFFFD)
        || (codePoint >= 0x10000 && codePoint <= 0x10FFFF);
  }
}
