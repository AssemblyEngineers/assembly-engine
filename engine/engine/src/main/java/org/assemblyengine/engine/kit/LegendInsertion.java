package org.assemblyengine.engine.kit;

import java.util.List;
import java.util.stream.Collectors;
import org.assemblyengine.engine.editor.KitPaint;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Writes new letters into a legend's record, laid out as the record is, without moving anything it
/// holds.
final class LegendInsertion {
  private LegendInsertion() {}

  /// The one insertion that adds the letters after the record's last.
  ///
  /// @param text the code points of the kit
  /// @param added the new letters, at least one, in the order to write them
  static KitPaint.Edit of(int[] text, RecordValue legend, List<Kit.Letter> added) {
    List<String> written =
        added.stream().map(letter -> letter.letter() + " = " + letter.paint()).toList();
    List<Member> members = Judge.written(legend);
    if (members.isEmpty()) return intoEmpty(text, legend.offset() + 1, written);

    Member last = members.getLast();
    WordValue word = (WordValue) last.value();
    // A word is ASCII, so it has as many code points as characters.
    int end = word.offset() + word.text().length();
    int after = end;
    while (isBlank(text[after])) after++;

    // Only spaces and tabs can stand between the last word and a brace that ends its line.
    return text[after] == '}'
        ? new KitPaint.Edit(end, end, following(written))
        : onLines(text, last, end, written);
  }

  /// A record with no letter takes them after its opening brace.
  private static KitPaint.Edit intoEmpty(int[] text, int at, List<String> written) {
    String closing = text[at] == '}' ? " " : "";
    return new KitPaint.Edit(at, at, following(written) + closing);
  }

  private static String following(List<String> written) {
    return written.stream().map(member -> " " + member).collect(Collectors.joining());
  }

  /// A line for each letter after the line the last word ends on, so that a comment at the end of
  /// that line stays with its letter. Each is indented as the line of the last letter's name is and
  /// ended as the last word's line is.
  private static KitPaint.Edit onLines(int[] text, Member last, int end, List<String> written) {
    int feed = end;
    while (text[feed] != '\n') feed++;
    String lineBreak = text[feed - 1] == '\r' ? "\r\n" : "\n";

    int start = last.name().offset();
    while (start > 0 && text[start - 1] != '\n') start--;
    int first = start;
    while (isBlank(text[first])) first++;
    String indent = new String(text, start, first - start);

    String lines =
        written.stream().map(member -> indent + member + lineBreak).collect(Collectors.joining());
    return new KitPaint.Edit(feed + 1, feed + 1, lines);
  }

  private static boolean isBlank(int character) {
    return character == ' ' || character == '\t';
  }
}
