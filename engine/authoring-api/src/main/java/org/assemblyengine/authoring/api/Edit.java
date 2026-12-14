package org.assemblyengine.authoring.api;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;
import org.assemblyengine.extension.api.Name;

/// The text of one member of the edited element, as a design file would write it. It names no
/// element, so an edit only ever changes the element of its tool session.
///
/// The factories write the spelling a design file takes for a kind of value, so a tool never quotes
/// a word or a string by hand: [#word] and [#words] for a member that takes a choice or an element
/// name, and [#string] for one that takes text. The constructor stays for a number, a box or a list
/// of records.
///
/// @param member the member to set
/// @param text the member's value as text
public record Edit(Name member, String text) {
  /// Checks the parts.
  ///
  /// @throws NullPointerException when a part is null
  public Edit {
    Objects.requireNonNull(member, "an edit needs its member");
    Objects.requireNonNull(text, "an edit needs its text");
  }

  /// An edit that sets a member to a word, which a design file writes without quotes.
  ///
  /// @param member the member to set
  /// @param word the word, such as a choice or the name of an element
  /// @throws NullPointerException when an argument is null
  public static Edit word(Name member, Name word) {
    Objects.requireNonNull(word, "an edit needs its word");
    return new Edit(member, word.text());
  }

  /// An edit that sets a member to a list of words, such as `[west_abut, east_abut]`, or `[]` for
  /// none.
  ///
  /// @param member the member to set
  /// @param words the words, in order
  /// @throws NullPointerException when an argument is null or the list holds null
  public static Edit words(Name member, List<Name> words) {
    Objects.requireNonNull(words, "an edit needs its words");
    String items =
        words.stream()
            .map(word -> Objects.requireNonNull(word, "an edit needs each word").text())
            .collect(Collectors.joining(", "));
    return new Edit(member, "[" + items + "]");
  }

  /// An edit that sets a member to a string, which a design file writes in quotes, with each
  /// backslash and each quote of the text written as an escape.
  ///
  /// @param member the member to set
  /// @param text the characters the string holds
  /// @throws NullPointerException when an argument is null
  /// @throws IllegalArgumentException when the text holds a character a string cannot hold: a
  ///   control character, a character outside the Unicode scalar values, or U+FFFE or U+FFFF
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
