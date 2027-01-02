package org.assemblyengine.engine.language.syntax;

import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.Comment;
import org.assemblyengine.engine.language.syntax.Syntax.Each;
import org.assemblyengine.engine.language.syntax.Syntax.Entry;
import org.assemblyengine.engine.language.syntax.Syntax.FileItem;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.ListEntry;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.NumberValue;
import org.assemblyengine.engine.language.syntax.Syntax.Parameter;
import org.assemblyengine.engine.language.syntax.Syntax.ParameterEntry;
import org.assemblyengine.engine.language.syntax.Syntax.Parameters;
import org.assemblyengine.engine.language.syntax.Syntax.Placeholder;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Scalar;
import org.assemblyengine.engine.language.syntax.Syntax.StringValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;

/// Writes a parsed file in canonical form: two-space indentation, a blank line between top-level
/// blocks, and every comment kept where it stood. A decimal loses the zeros that end it and a
/// fraction is reduced, each staying in its form, and a word and a string are written as their
/// tokens. Nothing else of a file's text is rewritten. Canonical form reads no schema, so it
/// applies to a file whose blocks would fail binding as it does to a valid one.
///
/// A block is written on several lines. A record value, which is the value of a member or an item
/// of a list, is written on one line, `{ a = 1 b = 2 }`, when it holds no comment and no list that
/// holds a record and its line is at most 120 code points. Any other record takes a line for each
/// member, and each record value inside it is decided by its own line. A list that holds a record
/// or a comment takes a line for each item and each comment. Any other list stays on one line while
/// the line that holds it is at most 120 code points, and takes a line for each item when it is
/// longer.
///
/// The text depends only on the tree, so the same tree gives the same bytes under any locale, and
/// writing the canonical form of a file already in canonical form gives that file back.
public final class Canonical {
  private static final String INDENT = "  ";

  /// The most code points a line may hold for a list or a record to be written on it whole.
  private static final int LIMIT = 120;

  /// What is done with a list that holds no record and no comment when its line is too long.
  private enum LongLists {
    /// It takes a line for each item.
    BREAK,
    /// It stays on one line, which an element's digest asks for, so that a rule which breaks a long
    /// line never changes a digest.
    KEEP
  }

  private final LongLists longLists;

  private Canonical(LongLists longLists) {
    this.longLists = longLists;
  }

  /// Where a list or a record is written: the indentation level of its line, the code points that
  /// stand before it on the line, and whether a comma follows it. The line of a value is what
  /// decides whether it fits.
  private record Place(int depth, int before, boolean comma) {
    /// The length in code points of a line that holds a value whose one-line form has this width.
    int line(int width) {
      return INDENT.length() * depth + before + width + (comma ? 1 : 0);
    }
  }

  /// The canonical text of a file, which is empty for a file with no blocks and no comments.
  public static String of(Syntax.FileTree tree) {
    return file(tree, _ -> Set.of());
  }

  /// The canonical text of a kit file, which is that of a design file except for the `rows` list of
  /// a `section` entry: its rows are a picture, so a list that holds any takes a line for each,
  /// whatever its width.
  public static String ofKit(Syntax.FileTree tree) {
    return file(tree, block -> block.type().text().equals("section") ? Set.of("rows") : Set.of());
  }

  /// The text of a file, where `pictures` names the members of each block whose lists take a line
  /// for each item.
  private static String file(Syntax.FileTree tree, Function<Block, Set<String>> pictures) {
    var out = new StringBuilder();
    var canonical = new Canonical(LongLists.BREAK);
    List<FileItem> items = tree.items();
    for (int i = 0; i < items.size(); i++) {
      switch (items.get(i)) {
        case Comment comment -> out.append(comment.text()).append('\n');
        case Block block -> {
          canonical.block(block, 0, pictures.apply(block), out);
          // A blank line separates a top-level block from whatever follows it.
          if (i < items.size() - 1) {
            out.append('\n');
          }
        }
      }
    }

    return out.toString();
  }

  /// The text of one member as an element's digest covers it: the lines canonical form writes for
  /// the member in a block at the top level of a file, without any comment in it, and with every
  /// list that holds no record on one line whatever its length, so that a rule which breaks a long
  /// line never changes a digest.
  public static String memberText(Member member) {
    var out = new StringBuilder();
    out.append(INDENT).append(member.name().text()).append(" = ");
    new Canonical(LongLists.KEEP).value(withoutComments(member.value()), place(member), out);

    return out.toString();
  }

  /// The text [#memberText(Member)] gives a member whose value is a word, so that a digest covers a
  /// default element as it covers one a design writes.
  public static String wordText(String name, String word) {
    return INDENT + name + " = " + word + "\n";
  }

  /// The value as written for a member in a top-level block, without its final line feed.
  public static String valueText(Member member) {
    var out = new StringBuilder();
    new Canonical(LongLists.BREAK).value(member.value(), place(member), out);
    return out.substring(0, out.length() - 1);
  }

  /// The place of the value of a member of a block at the top level of a file.
  private static Place place(Member member) {
    return new Place(1, codePoints(member.name().text()) + 3, false);
  }

  /// A value with every comment inside it left out.
  private static Value withoutComments(Value value) {
    return switch (value) {
      case Scalar _, NumberValue _ -> value;
      case ListValue list ->
          new ListValue(
              list.offset(),
              list.items().stream().<ListEntry>map(Canonical::withoutComments).toList());
      case RecordValue record ->
          new RecordValue(
              record.offset(),
              record.entries().stream()
                  .filter(Member.class::isInstance)
                  .map(Member.class::cast)
                  .<Entry>map(member -> new Member(member.name(), withoutComments(member.value())))
                  .toList());
    };
  }

  /// Keep the written header, including the distinction between absent and empty parentheses.
  private void block(Block block, int depth, Set<String> pictures, StringBuilder out) {
    var header = new StringBuilder();
    block
        .declaration()
        .ifPresent(declaration -> header.append(declaration.keyword().text()).append(' '));
    header.append(block.type().text()).append(' ').append(block.name().text());
    block
        .declaration()
        .flatMap(declaration -> declaration.parameters())
        .ifPresent(parameters -> parameters(parameters, depth, header));
    block
        .call()
        .ifPresent(call -> {
          header.append(" = ").append(call.name().text());
          call.parameters().ifPresent(parameters -> parameters(parameters, depth, header));
        });
    out.append(header);
    if (!block.hasBody()) {
      out.append('\n');
    } else if (depth == 0) {
      out.append(' ');
      record(block.body(), depth, pictures, out);
    } else {
      nestedBody(block.body(), header, depth, out);
    }
  }

  /// Write a named row with its own arguments and the same body layout as a nested block.
  private void row(Each row, int depth, StringBuilder out) {
    var header = new StringBuilder(row.keyword().text()).append(' ').append(row.name().text());
    row.parameters().ifPresent(parameters -> parameters(parameters, depth, header));
    out.append(header);
    nestedBody(row.body(), header, depth, out);
  }

  private void nestedBody(RecordValue body, StringBuilder header, int depth, StringBuilder out) {
    var place = new Place(depth, lastLineWidth(header, depth) + 1, false);
    out.append(' ').append(recordValue(body, place)).append('\n');
  }

  /// A wrapped header ends on a line already indented by the block's depth.
  private static int lastLineWidth(StringBuilder header, int depth) {
    int start = header.lastIndexOf("\n") + 1;
    if (start != 0) start += INDENT.length() * depth;
    return header.codePointCount(start, header.length());
  }

  /// Use the same comment placement and line limit as for a list.
  private void parameters(Parameters parameters, int depth, StringBuilder header) {
    List<ParameterEntry> entries = parameters.entries();
    if (entries.stream()
        .allMatch(entry ->
            entry instanceof Parameter parameter
                && parameter.value().map(Canonical::oneLine).orElse(true))) {
      String text =
          parameters.items().stream()
              .map(Canonical::oneLineParameter)
              .collect(Collectors.joining(", ", "(", ")"));
      if (entries.isEmpty()
          || new Place(depth, lastLineWidth(header, depth), false).line(codePoints(text))
              <= LIMIT) {
        header.append(text);
        return;
      }
    }
    header.append("(\n");
    int remaining = parameters.items().size();
    for (ParameterEntry entry : entries) {
      header.append(INDENT.repeat(depth + 1));
      if (entry instanceof Comment comment) {
        header.append(comment.text());
      } else if (entry instanceof Parameter parameter) {
        int before = codePoints(parameter.name().text()) + 3;
        writeParameter(parameter, new Place(depth + 1, before, --remaining > 0), header);
      }
      header.append('\n');
    }
    header.append(INDENT.repeat(depth)).append(')');
  }

  private static String oneLineParameter(Parameter parameter) {
    return parameter.name().text()
        + parameter.value().map(value -> " = " + oneLineText(value)).orElse("");
  }

  /// Write one parameter on its own line, counting the assignment and any comma in the value's line
  /// budget.
  private void writeParameter(Parameter parameter, Place place, StringBuilder out) {
    out.append(parameter.name().text());
    parameter
        .value()
        .ifPresent(value -> {
          out.append(" = ");
          value(value, place, out);
          out.setLength(out.length() - 1);
        });
    if (place.comma()) out.append(',');
  }

  /// Writes a record's braces and entries on several lines, after the text that owns it has been
  /// written on the same line, and the line feed that ends it. A member that `pictures` names, when
  /// its value is a list that holds an item, takes a line for each one.
  private void record(RecordValue record, int depth, Set<String> pictures, StringBuilder out) {
    if (record.entries().isEmpty()) {
      out.append("{}\n");
      return;
    }

    out.append("{\n");
    for (Entry entry : record.entries()) {
      out.append(INDENT.repeat(depth + 1));
      switch (entry) {
        case Comment comment -> out.append(comment.text()).append('\n');
        case Block block -> block(block, depth + 1, Set.of(), out);
        case Each row -> row(row, depth + 1, out);
        case Member member -> {
          String name = member.name().text();
          out.append(name).append(" = ");
          if (pictures.contains(name)
              && member.value() instanceof ListValue list
              && !list.items().isEmpty()) {
            lines(list, depth + 1, out);
            out.append('\n');
          } else {
            // The name and the equals sign stand before a value on its line.
            value(member.value(), new Place(depth + 1, codePoints(name) + 3, false), out);
          }
        }
      }
    }
    out.append(INDENT.repeat(depth)).append("}\n");
  }

  /// Writes a member's value, and the line feed that ends its line.
  private void value(Value value, Place place, StringBuilder out) {
    switch (value) {
      case RecordValue record -> out.append(recordValue(record, place)).append('\n');
      case ListValue list -> {
        list(list, place, out);
        out.append('\n');
      }
      case Scalar scalar -> out.append(scalar(scalar)).append('\n');
      case NumberValue number -> out.append(Numbers.canonical(number.text())).append('\n');
    }
  }

  /// A record value at a place, without the line feed that ends its line: its one-line form when it
  /// can be written on one line and its line fits, and one member to a line otherwise.
  private String recordValue(RecordValue record, Place place) {
    if (oneLine(record)) {
      String text = oneLineText(record);
      if (place.line(codePoints(text)) <= LIMIT) {
        return text;
      }
    }

    var text = new StringBuilder();
    record(record, place.depth(), Set.of(), text);
    return text.substring(0, text.length() - 1);
  }

  /// Whether a record can be written on one line: it holds no comment and no list that holds a
  /// record or a comment, at any depth. Whether its line fits is for the place to say.
  private static boolean oneLine(RecordValue record) {
    for (Entry entry : record.entries()) {
      if (!(entry instanceof Member member && oneLine(member.value()))) {
        return false;
      }
    }

    return true;
  }

  /// Whether a value of a member can be written on one line: a list is when it holds no record and
  /// no comment, and a record is when [#oneLine(RecordValue)] says so.
  private static boolean oneLine(Value value) {
    return switch (value) {
      case Scalar _, NumberValue _ -> true;
      case ListValue list -> !onLines(list);
      case RecordValue record -> oneLine(record);
    };
  }

  /// The one-line form of a record that can be written on one line.
  private static String oneLineText(RecordValue record) {
    if (record.entries().isEmpty()) {
      return "{}";
    }

    String members =
        record.entries().stream()
            .map(entry -> (Member) entry)
            .map(member -> member.name().text() + " = " + oneLineText(member.value()))
            .collect(Collectors.joining(" "));
    return "{ " + members + " }";
  }

  /// The one-line form of a value that can be written on one line.
  private static String oneLineText(Value value) {
    return switch (value) {
      case Scalar scalar -> scalar(scalar);
      case NumberValue number -> Numbers.canonical(number.text());
      case ListValue list -> oneLineText(list);
      case RecordValue record -> oneLineText(record);
    };
  }

  /// Writes a list at a place, without the line feed that ends its line. A list that holds a record
  /// or a comment is always on lines, and any other when its line does not fit.
  private void list(ListValue list, Place place, StringBuilder out) {
    if (onLines(list) || (longLists == LongLists.BREAK && !fits(list, place))) {
      lines(list, place.depth(), out);
    } else {
      out.append(oneLineText(list));
    }
  }

  /// Whether the line that holds a list is within the limit when the list is written whole. A list
  /// with no item has none to put on a line of its own, so it is always written whole.
  private static boolean fits(ListValue list, Place place) {
    return list.items().isEmpty() || place.line(codePoints(oneLineText(list))) <= LIMIT;
  }

  /// Whether a list is written on lines of its own, which is when it holds a record or a comment.
  private static boolean onLines(ListValue list) {
    return list.entries().stream()
        .anyMatch(entry -> entry instanceof RecordValue || entry instanceof Comment);
  }

  /// Writes a list on lines of its own: each item and each comment on a line one level in, a comma
  /// after every item but the last, and the closing bracket at the indentation of the line the list
  /// starts on. A comment stands after the comma of the item before it, wherever it was written
  /// relative to that comma. An item is never broken, but an item that is a list or a record is
  /// written by the line it starts, as any list or record is.
  private void lines(ListValue list, int depth, StringBuilder out) {
    List<ListEntry> entries = list.entries();
    int last = lastItem(entries);

    out.append("[\n");
    for (int i = 0; i < entries.size(); i++) {
      out.append(INDENT.repeat(depth + 1));
      var item = new Place(depth + 1, 0, i < last);
      switch (entries.get(i)) {
        case Comment comment -> out.append(comment.text());
        case RecordValue record -> out.append(recordValue(record, item));
        // An item starts its own line one level in, with only the comma that follows it.
        case ListValue inner -> list(inner, item, out);
        case Scalar scalar -> out.append(scalar(scalar));
        case NumberValue number -> out.append(Numbers.canonical(number.text()));
      }
      if (i < last && !(entries.get(i) instanceof Comment)) {
        out.append(',');
      }
      out.append('\n');
    }
    out.append(INDENT.repeat(depth)).append(']');
  }

  /// The index of the last item among a list's entries, or -1 for a list that holds only comments.
  private static int lastItem(List<ListEntry> entries) {
    int last = -1;
    for (int i = 0; i < entries.size(); i++) {
      if (entries.get(i) instanceof Value) {
        last = i;
      }
    }

    return last;
  }

  /// A list with each list inside it, on one line.
  private static String oneLineText(ListValue list) {
    String items =
        list.items().stream().map(Canonical::oneLineItem).collect(Collectors.joining(", "));
    return "[" + items + "]";
  }

  /// Writes a list item on one line.
  private static String oneLineItem(Value item) {
    return switch (item) {
      case Scalar scalar -> scalar(scalar);
      case ListValue list -> oneLineText(list);
      case RecordValue _ -> throw new IllegalArgumentException("a record is no item of this list");
      case NumberValue number -> Numbers.canonical(number.text());
    };
  }

  /// The number of Unicode code points of a text, which is how a line is measured.
  private static int codePoints(String text) {
    return text.codePointCount(0, text.length());
  }

  /// A scalar as the file spells it, which the grammar leaves no other spelling for.
  private static String scalar(Scalar scalar) {
    return switch (scalar) {
      case IntegerValue integer -> integer.text();
      case StringValue string -> string.spelling();
      case WordValue word -> word.text();
      case Placeholder input -> "$" + input.text();
    };
  }
}
