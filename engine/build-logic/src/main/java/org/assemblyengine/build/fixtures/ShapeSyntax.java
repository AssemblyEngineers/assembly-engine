package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;

/// The parse tree of a design file under the language grammar, as the checks of the member shapes
/// and of list wrapping read it: the blocks of a file, the members of a record, the items and
/// comments of a list, and the pieces of a file's text that those checks write for themselves.
final class ShapeSyntax {
  private ShapeSyntax() {}

  /// The blocks of a file, in order.
  static List<Ebnf.Symbol> blocks(Ebnf.Symbol file) {
    return file.all("block");
  }

  /// The members of a record or a block's record, in order.
  static List<Ebnf.Symbol> members(Ebnf.Symbol record) {
    return record.all("member");
  }

  /// The value of a member: an `Integer`, a `String`, a `list` or a `record`.
  static Ebnf.Symbol value(Ebnf.Symbol member) {
    return (Ebnf.Symbol) member.first("value").children().getFirst();
  }

  /// The items of a list, each a `listItem` or a `record`, with the comments between them left out.
  static List<Ebnf.Symbol> items(Ebnf.Symbol list) {
    return layout(list).stream().filter(symbol -> !symbol.name().equals("Comment")).toList();
  }

  /// Whether a comment stands anywhere between the brackets of the list's own items.
  static boolean hasComment(Ebnf.Symbol list) {
    return layout(list).stream().anyMatch(symbol -> symbol.name().equals("Comment"));
  }

  /// Whether a list holds a record.
  static boolean holdsRecord(Ebnf.Symbol list) {
    return items(list).stream().anyMatch(item -> item.name().equals("record"));
  }

  // The items and comments of a list in the order of the text, at the list's own level.
  static List<Ebnf.Symbol> layout(Ebnf.Symbol list) {
    return Language.listLayout(list);
  }

  static String oneLine(int[] text, Ebnf.Symbol item) {
    if (!item.all("scalar").isEmpty()) {
      return Language.spelling(text, item.first("scalar"));
    }

    List<String> scalars =
        item.first("scalarList").all("scalar").stream()
            .map(s -> Language.spelling(text, s))
            .toList();
    return "[" + String.join(", ", scalars) + "]";
  }

  static List<Ebnf.Symbol> fileItems(Ebnf.Symbol file) {
    var items = new ArrayList<Ebnf.Symbol>();
    for (Ebnf.Node child : file.children()) {
      if (child instanceof Ebnf.Symbol symbol) {
        switch (symbol.name()) {
          case "Gap" -> items.addAll(symbol.all("Comment"));
          case "block", "definition", "Comment" -> items.add(symbol);
          default -> {}
        }
      }
    }
    return List.copyOf(items);
  }

  static List<Ebnf.Symbol> recordItems(Ebnf.Symbol record) {
    var items = new ArrayList<Ebnf.Symbol>();
    for (Ebnf.Node child : record.children()) {
      if (child instanceof Ebnf.Symbol symbol) {
        switch (symbol.name()) {
          case "Gap" -> items.addAll(symbol.all("Comment"));
          case "member", "block", "row" -> items.add(symbol);
          default -> {}
        }
      }
    }
    return List.copyOf(items);
  }

  // A comment keeps its text without the spaces and tabs that end it.
  static String comment(int[] text, Ebnf.Symbol comment) {
    String spelling = Language.spelling(text, comment);
    int end = spelling.length();
    while (end > 0 && (spelling.charAt(end - 1) == ' ' || spelling.charAt(end - 1) == '\t')) {
      end--;
    }
    return spelling.substring(0, end);
  }

  static void indent(int depth, StringBuilder out) {
    out.append("  ".repeat(depth));
  }
}
