package org.assemblyengine.build.fixtures;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.build.reference.Ebnf;
import org.assemblyengine.build.reference.Language;

/// The canonical form of a design file when a list that does not fit a line is written one item to
/// a line, and the situations the file showed that a formatter could get wrong. The form is written
/// here from the tokens alone, as the contract has it, and not by the language reader the engine's
/// grammar feeds.
final class WrapSyntax {
  /// The longest line, in code points, on which a list is written whole.
  static final int LIMIT = 120;

  /// A canonical form and the situations the file showed on the way to it.
  record Written(String text, Set<String> facts) {}

  // What a list is the value or the item of, which decides the facts it shows.
  private enum Role {
    MEMBER,
    RECORD_MEMBER,
    ITEM,
    COMMENTED_ITEM;

    boolean isItem() {
      return this == ITEM || this == COMMENTED_ITEM;
    }
  }

  // Where a list is written: the indentation of its line, the code points before it on the line,
  // and whether a comma follows it.
  private record Place(int indent, int label, boolean comma, Role role) {
    int line(int width) {
      return indent + label + width + (comma ? 1 : 0);
    }
  }

  private final int[] text;
  private final StringBuilder out = new StringBuilder();
  private final Set<String> facts = new TreeSet<>();

  private WrapSyntax(int[] text) {
    this.text = text;
  }

  /// The canonical form of a file that matches the language grammar, with the wrapping situations
  /// the file showed. The text is that of tuned syntax, which writes a record that fits on one
  /// line; the situations are those of the lists, which a one-line record holds whole.
  static Written canonical(Language.Source source) {
    var writer = new WrapSyntax(source.text());
    writer.file(source.tree().orElseThrow());
    return new Written(TunedCanonical.canonical(source).text(), writer.facts);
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
      out.append(spelling(names.get(0))).append(' ').append(spelling(names.get(1))).append(' ');
      record(item.first("record"), 0, false);
      out.append('\n');
      if (i < items.size() - 1) {
        out.append('\n');
      }
    }
  }

  // A record up to its closing brace, with no line feed after it. Its members are those of a record
  // that is an item of a list when `listed` says so.
  private void record(Ebnf.Symbol record, int depth, boolean listed) {
    List<Ebnf.Symbol> items = ShapeSyntax.recordItems(record);
    if (items.isEmpty()) {
      out.append("{}");
      return;
    }

    out.append("{\n");
    for (Ebnf.Symbol item : items) {
      ShapeSyntax.indent(depth + 1, out);
      if (item.name().equals("Comment")) {
        out.append(ShapeSyntax.comment(text, item)).append('\n');
      } else if (item.name().equals("block")) {
        List<Ebnf.Symbol> names = item.all("Name");
        out.append(spelling(names.get(0))).append(' ').append(spelling(names.get(1))).append(' ');
        record(item.first("record"), depth + 1, false);
        out.append('\n');
      } else {
        member(item, depth + 1, listed);
      }
    }
    ShapeSyntax.indent(depth, out);
    out.append('}');
  }

  private void member(Ebnf.Symbol member, int depth, boolean listed) {
    String name = spelling(member.first("Name"));
    out.append(name).append(" = ");
    Ebnf.Symbol value = ShapeSyntax.value(member);
    switch (value.name()) {
      case "record" -> record(value, depth, false);
      case "list" ->
          list(
              value,
              new Place(
                  2 * depth,
                  codePoints(name) + 3,
                  false,
                  listed ? Role.RECORD_MEMBER : Role.MEMBER));
      default -> out.append(spelling(value));
    }
    out.append('\n');
  }

  // A list that holds a record or a comment has no one-line form, and any other is written on one
  // line when its line fits.
  private void list(Ebnf.Symbol list, Place place) {
    List<Ebnf.Symbol> items = ShapeSyntax.items(list);
    boolean record = ShapeSyntax.holdsRecord(list);
    if (record || ShapeSyntax.hasComment(list)) {
      if (!record && place.line(codePoints(oneLine(items))) <= LIMIT) {
        facts.add("comment-forces-lines");
      }
      wrapped(list, place);
      return;
    }

    String oneLine = oneLine(items);
    if (fits(oneLine, spelling(list), items.size(), place)) {
      out.append(oneLine);
    } else {
      wrapped(list, place);
    }
  }

  private String oneLine(List<Ebnf.Symbol> items) {
    return "["
        + String.join(", ", items.stream().map(item -> ShapeSyntax.oneLine(text, item)).toList())
        + "]";
  }

  // A list inside a list holds scalars alone.
  private void inner(Ebnf.Symbol scalars, Place place) {
    List<String> items = scalars.all("scalar").stream().map(this::spelling).toList();
    String oneLine = "[" + String.join(", ", items) + "]";
    if (fits(oneLine, spelling(scalars), items.size(), place)) {
      out.append(oneLine);
      return;
    }

    facts.add("wrapped");
    out.append("[\n");
    for (int i = 0; i < items.size(); i++) {
      ShapeSyntax.indent(place.indent() / 2 + 1, out);
      out.append(items.get(i)).append(i < items.size() - 1 ? "," : "").append('\n');
      itemLine(place.indent() + 2, items.get(i), i < items.size() - 1);
    }
    ShapeSyntax.indent(place.indent() / 2, out);
    out.append(']');
  }

  private void wrapped(Ebnf.Symbol list, Place place) {
    int depth = place.indent() / 2;
    Role role = ShapeSyntax.hasComment(list) ? Role.COMMENTED_ITEM : Role.ITEM;
    List<Ebnf.Symbol> layout = ShapeSyntax.layout(list);
    int last = lastItem(layout);

    facts.add("wrapped");
    out.append("[\n");
    for (int i = 0; i < layout.size(); i++) {
      Ebnf.Symbol entry = layout.get(i);
      ShapeSyntax.indent(depth + 1, out);
      if (entry.name().equals("Comment")) {
        out.append(ShapeSyntax.comment(text, entry)).append('\n');
        continue;
      }

      item(entry, new Place(2 * (depth + 1), 0, i < last, role));
      out.append(i < last ? "," : "").append('\n');
    }
    ShapeSyntax.indent(depth, out);
    out.append(']');
  }

  // An item of a wrapped list: a record, a scalar, or a list of scalars judged by its own line.
  private void item(Ebnf.Symbol entry, Place place) {
    if (entry.name().equals("record")) {
      record(entry, place.indent() / 2, true);
    } else if (entry.all("scalar").isEmpty()) {
      inner(entry.first("scalarList"), place);
    } else {
      String scalar = spelling(entry.first("scalar"));
      out.append(scalar);
      itemLine(place.indent(), scalar, place.comma());
    }
  }

  private void itemLine(int indent, String scalar, boolean comma) {
    if (indent + codePoints(scalar) + (comma ? 1 : 0) > LIMIT) {
      facts.add("item-past-limit");
    }
  }

  // Decides whether a list that has a one-line form is written whole, and records what the decision
  // turned on. An empty list is always written whole.
  private boolean fits(String oneLine, String source, int size, Place place) {
    int width = codePoints(oneLine);
    int length = place.line(width);
    boolean fits = size == 0 || length <= LIMIT;
    if (fits) {
      kept(oneLine, source, size, place, length);
    } else {
      turned(oneLine, source, size, place, width, length);
    }
    layout(source, size, place, fits);
    return fits;
  }

  // The author's own spacing of a list can put its line on the other side of the limit from the
  // one-line form, which the choice must not follow.
  private void layout(String source, int size, Place place, boolean fits) {
    boolean wide = place.line(codePoints(source)) > LIMIT;
    if (size > 0 && fits && wide) {
      facts.add("layout-wider-kept");
    } else if (size > 0 && !fits && !wide) {
      facts.add("layout-narrower-wrapped");
    }
  }

  private void kept(String oneLine, String source, int size, Place place, int length) {
    if (length == LIMIT) {
      facts.add("at-limit");
      if (place.role().isItem() && !place.comma()) {
        facts.add(place.role() == Role.ITEM ? "last-item-no-comma" : "commented-last-at-limit");
      }
    }
    if (size == 0 && length > LIMIT) {
      facts.add("empty-list-past-limit");
    }
    if (source.indexOf('\n') >= 0) {
      facts.add("hand-wrapped-joined");
    }
    if (place.role().isItem()) {
      facts.add(place.role() == Role.ITEM ? "inner-one-line" : "commented-inner-one-line");
    }

    // The count of code points fits, so a count of another unit is what would take the line over.
    int fixed = place.line(0);
    if (size > 0 && fixed + oneLine.length() > LIMIT) {
      facts.add("kept-utf16-over");
    } else if (size > 0 && fixed + oneLine.getBytes(StandardCharsets.UTF_8).length > LIMIT) {
      facts.add("kept-bytes-over");
    }
  }

  // The first part of the line that takes it past the limit, in the order the line is made.
  private void turned(String oneLine, String source, int size, Place place, int width, int length) {
    if (length == LIMIT + 1) {
      facts.add("past-limit");
    }
    facts.add(source.indexOf('\n') < 0 ? "one-line-wrapped" : "wrapped-by-hand");
    if (size == 1) {
      facts.add("single-item-wrapped");
    }
    // The marks are what take the line past the limit when a count without them would fit.
    if (marks(oneLine) > 0 && length - marks(oneLine) <= LIMIT) {
      facts.add("combining-mark-past-limit");
    }

    String tip = tip(place, width);
    facts.add(tip);
    if (tip.equals("text-past") && place.role() == Role.ITEM) {
      facts.add("item-text-past");
    }
    if (place.role() == Role.ITEM && tip.equals("comma-tipped")) {
      facts.add("inner-comma-tipped");
    }
    if (place.role() == Role.COMMENTED_ITEM) {
      facts.add("commented-inner-wrapped");
      if (tip.equals("comma-tipped")) {
        facts.add("commented-comma-tipped");
      }
    }
    if (place.role() == Role.RECORD_MEMBER && tip.startsWith("indent-tipped")) {
      facts.add("listed-record-indent-tipped");
    }
  }

  private static String tip(Place place, int width) {
    if (width > LIMIT) {
      return "text-past";
    }
    if (width + place.label() > LIMIT) {
      return "name-tipped";
    }
    if (width + place.label() + place.indent() > LIMIT) {
      return "indent-tipped-" + place.indent();
    }
    return "comma-tipped";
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

  private String spelling(Ebnf.Node node) {
    return Language.spelling(text, node);
  }

  // The code points of a text that combine with the one before them.
  private static int marks(String value) {
    return (int)
        value.codePoints().filter(c -> Character.getType(c) == Character.NON_SPACING_MARK).count();
  }

  private static int codePoints(String value) {
    return value.codePointCount(0, value.length());
  }
}
