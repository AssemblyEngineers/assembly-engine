package org.assemblyengine.build.fixtures;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;

/// The canonical form of a design file in tuned syntax: a word written as its token, a record value
/// written on one line when it holds no list of records and no comment and its line fits, and a
/// list wrapped when its line does not fit. The form is written here from the tokens alone, as the
/// contract has it, and not by the language reader the engine's grammar feeds.
final class TunedCanonical {
  /// The longest line, in code points, on which a list or a record value is written whole.
  static final int LIMIT = 120;

  // Where a list or a record value is written: the indentation of its line, the code points before
  // it on the line, and whether a comma follows it.
  private record Place(int indent, int label, boolean comma) {
    int line(int width) {
      return indent + label + width + (comma ? 1 : 0);
    }
  }

  /// A canonical form and the situations writing it showed, which tell which rules a case
  /// exercises.
  record Written(String text, Set<String> facts) {}

  private final int[] text;
  private final StringBuilder out = new StringBuilder();
  private final Set<String> facts = new TreeSet<>();
  // How many record values written one member to a line enclose the value being written.
  private int expanded;
  // Whether the file is a kit, and whether the block being written is one of its sections.
  private final boolean kit;
  private boolean section;

  private TunedCanonical(int[] text, boolean kit) {
    this.text = text;
    this.kit = kit;
  }

  /// The canonical form of a file that matches the tuned syntax grammar.
  static Written canonical(Language.Source source) {
    var writer = new TunedCanonical(source.text(), false);
    writer.file(source.tree().orElseThrow());
    return new Written(writer.out.toString(), Set.copyOf(writer.facts));
  }

  /// The canonical form of a kit file, which is that of a design file but for the rows of a
  /// section: they are a picture, so each has a line of its own whether or not they would fit on
  /// one.
  static String kit(Language.Source source) {
    var writer = new TunedCanonical(source.text(), true);
    writer.file(source.tree().orElseThrow());
    return writer.out.toString();
  }

  /// Whether a record value may be written on one line when its line fits: it holds no list that
  /// holds a record, no nested block and no comment, at any depth.
  static boolean joinable(Ebnf.Symbol record) {
    return Language.all(record, "Comment").isEmpty()
        && Language.all(record, "block").isEmpty()
        && Language.all(record, "row").isEmpty()
        && Language.all(record, "recordItems").isEmpty();
  }

  /// The one-line form of a record value, `{`, its members separated by spaces and `}`.
  static String oneLine(int[] text, Ebnf.Symbol record) {
    return new TunedCanonical(text, false).oneLineRecord(record);
  }

  /// The length of a text in code points.
  static int length(String value) {
    return codePoints(value);
  }

  private void file(Ebnf.Symbol file) {
    List<Ebnf.Symbol> items = ShapeSyntax.fileItems(file);
    for (int i = 0; i < items.size(); i++) {
      Ebnf.Symbol item = items.get(i);
      if (item.name().equals("Comment")) {
        out.append(ShapeSyntax.comment(text, item)).append('\n');
        continue;
      }

      List<Ebnf.Symbol> names = item.all("Name");
      String head = Language.header(text, item, 0);
      if (item.all("record").isEmpty()) {
        out.append(head).append('\n');
        if (i < items.size() - 1) out.append('\n');
        continue;
      }
      Ebnf.Symbol record = item.first("record");
      boolean fits =
          !ShapeSyntax.members(record).isEmpty()
              && joinable(record)
              && codePoints(head + oneLineRecord(record)) <= LIMIT;
      if (fits) {
        facts.add("block-short");
      }

      section = kit && spelling(names.get(0)).equals("section");
      out.append(head);
      lines(record, 0);
      out.append('\n');
      if (i < items.size() - 1) {
        out.append('\n');
      }
    }
  }

  // A record one member to a line, up to its closing brace; `{}` when it holds nothing.
  private void lines(Ebnf.Symbol record, int depth) {
    List<Ebnf.Symbol> items = ShapeSyntax.recordItems(record);
    if (items.isEmpty()) {
      facts.add("record-empty");
      out.append("{}");
      return;
    }

    out.append("{\n");
    for (Ebnf.Symbol item : items) {
      ShapeSyntax.indent(depth + 1, out);
      if (item.name().equals("Comment")) {
        out.append(ShapeSyntax.comment(text, item)).append('\n');
      } else if (item.name().equals("block") || item.name().equals("row")) {
        String head = Language.header(text, item, depth + 1);
        out.append(head);
        if (!item.all("record").isEmpty()) {
          int before = head.lastIndexOf('\n') + 1;
          int width = head.codePointCount(before, head.length());
          int indent = 2 * (depth + 1);
          recordValue(
              item.first("record"), new Place(indent, before == 0 ? width : width - indent, false));
        }
        out.append('\n');
      } else {
        member(item, depth + 1);
      }
    }
    ShapeSyntax.indent(depth, out);
    out.append('}');
  }

  private void member(Ebnf.Symbol member, int depth) {
    String name = spelling(member.first("Name"));
    out.append(name).append(" = ");
    Ebnf.Symbol value = ShapeSyntax.value(member);
    Place place = new Place(2 * depth, codePoints(name) + 3, false);
    switch (value.name()) {
      case "record" -> recordValue(value, place);
      case "list" -> {
        if (section && depth == 1 && name.equals("rows") && !ShapeSyntax.items(value).isEmpty()) {
          wrapped(value, place);
        } else {
          list(value, place);
        }
      }
      default -> out.append(token(value));
    }
    out.append('\n');
  }

  // A record value on one line when it may be and its line fits, and one member to a line
  // otherwise.
  private void recordValue(Ebnf.Symbol record, Place place) {
    if (ShapeSyntax.recordItems(record).isEmpty()) {
      facts.add("record-empty");
      out.append("{}");
      return;
    }

    String oneLine = oneLineRecord(record);
    int line = place.line(codePoints(oneLine));
    boolean joinable = joinable(record);
    noteLength(joinable, line, place.comma(), oneLine);
    if (joinable && line <= LIMIT) {
      noteJoined(record, oneLine);
      out.append(oneLine);
      return;
    }

    if (!Language.all(record, "recordItems").isEmpty()) {
      facts.add("record-list-of-records");
    } else if (!Language.all(record, "Comment").isEmpty()) {
      facts.add("record-comment");
    }
    expanded++;
    lines(record, place.indent() / 2);
    expanded--;
  }

  // The lengths that decide a record on the limit: exactly the limit, one past it, and past it by
  // the comma alone. A record that holds a code point outside the Basic Multilingual Plane has a
  // line longer in UTF-16 units and in UTF-8 bytes than in code points, so it tells them apart.
  private void noteLength(boolean joinable, int line, boolean comma, String oneLine) {
    if (!joinable) {
      return;
    }
    boolean wide = oneLine.codePoints().anyMatch(Character::isSupplementaryCodePoint);
    if (line == LIMIT) {
      facts.add(wide ? "record-at-limit-wide" : "record-at-limit");
    }
    if (line == LIMIT + 1) {
      facts.add(wide ? "record-past-limit-wide" : "record-past-limit");
    }
    if (comma && line == LIMIT + 1) {
      facts.add("record-comma-tipped");
    }
  }

  // What joining a record shows: a record inside it, a record inside one on several lines, a record
  // the author broke over lines or spaced otherwise.
  private void noteJoined(Ebnf.Symbol record, String oneLine) {
    facts.add("record-joined");
    // The record itself is the first match.
    if (Language.all(record, "record").size() > 1) {
      facts.add("nested-one-line");
    }
    if (expanded > 0) {
      facts.add("record-lines-inner-joined");
    }
    String written = Language.spelling(text, record);
    if (written.contains("\n")) {
      facts.add("hand-broken-joined");
    } else if (!written.equals(oneLine)) {
      facts.add("record-spaces");
    }
  }

  private String oneLineRecord(Ebnf.Symbol record) {
    List<Ebnf.Symbol> members = ShapeSyntax.members(record);
    if (members.isEmpty()) {
      return "{}";
    }
    return "{ "
        + String.join(
            " ",
            members.stream()
                .map(m -> spelling(m.first("Name")) + " = " + oneLineValue(ShapeSyntax.value(m)))
                .toList())
        + " }";
  }

  private String oneLineValue(Ebnf.Symbol value) {
    return switch (value.name()) {
      case "record" -> oneLineRecord(value);
      case "list" -> oneLineList(ShapeSyntax.items(value));
      default -> token(value);
    };
  }

  // A list that holds a record or a comment is written one item to a line, and any other on one
  // line
  // when its line fits.
  private void list(Ebnf.Symbol list, Place place) {
    List<Ebnf.Symbol> items = ShapeSyntax.items(list);
    if (ShapeSyntax.holdsRecord(list) || ShapeSyntax.hasComment(list)) {
      wrapped(list, place);
      return;
    }

    String oneLine = oneLineList(items);
    if (items.isEmpty() || place.line(codePoints(oneLine)) <= LIMIT) {
      out.append(oneLine);
    } else {
      wrapped(list, place);
    }
  }

  private String oneLineList(List<Ebnf.Symbol> items) {
    return "["
        + String.join(
            ", ",
            items.stream()
                .map(item ->
                    item.name().equals("record")
                        ? oneLineRecord(item)
                        : ShapeSyntax.oneLine(text, item))
                .toList())
        + "]";
  }

  private void wrapped(Ebnf.Symbol list, Place place) {
    int depth = place.indent() / 2;
    List<Ebnf.Symbol> layout = ShapeSyntax.layout(list);
    int last = lastItem(layout);

    out.append("[\n");
    for (int i = 0; i < layout.size(); i++) {
      Ebnf.Symbol entry = layout.get(i);
      ShapeSyntax.indent(depth + 1, out);
      if (entry.name().equals("Comment")) {
        out.append(ShapeSyntax.comment(text, entry)).append('\n');
        continue;
      }

      item(entry, new Place(2 * (depth + 1), 0, i < last));
      out.append(i < last ? "," : "").append('\n');
    }
    ShapeSyntax.indent(depth, out);
    out.append(']');
  }

  // An item of a wrapped list: a record value, a scalar, or a list of scalars decided by its own
  // line.
  private void item(Ebnf.Symbol entry, Place place) {
    if (entry.name().equals("record")) {
      recordValue(entry, place);
    } else if (entry.all("scalar").isEmpty()) {
      inner(entry.first("scalarList"), place);
    } else {
      out.append(spelling(entry.first("scalar")));
    }
  }

  // A list inside a list holds scalars alone.
  private void inner(Ebnf.Symbol scalars, Place place) {
    List<String> items = scalars.all("scalar").stream().map(this::spelling).toList();
    String oneLine = "[" + String.join(", ", items) + "]";
    if (items.isEmpty() || place.line(codePoints(oneLine)) <= LIMIT) {
      out.append(oneLine);
      return;
    }

    out.append("[\n");
    for (int i = 0; i < items.size(); i++) {
      ShapeSyntax.indent(place.indent() / 2 + 1, out);
      out.append(items.get(i)).append(i < items.size() - 1 ? "," : "").append('\n');
    }
    ShapeSyntax.indent(place.indent() / 2, out);
    out.append(']');
  }

  private static int lastItem(List<Ebnf.Symbol> layout) {
    int last = -1;
    for (int i = 0; i < layout.size(); i++) {
      if (!layout.get(i).name().equals("Comment")) {
        last = i;
      }
    }
    return last;
  }

  // A token as canonical form writes it: a decimal or a fraction reduced, and any other as written.
  private String token(Ebnf.Symbol value) {
    return NumberSyntax.canonicalNumber(value.name(), spelling(value));
  }

  private String spelling(Ebnf.Node node) {
    return Language.spelling(text, node);
  }

  private static int codePoints(String value) {
    return value.codePointCount(0, value.length());
  }
}
