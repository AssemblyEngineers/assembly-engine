package org.assemblyengine.build.reference;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.build.findings.Finding;

/// A markdown file as the documentation gates read it: headings, tables and fenced blocks, each
/// with its 1-based line number. A line inside a fenced block is never read as a heading or a
/// table.
public final class Markdown {
  private static final Pattern HEADING = Pattern.compile("(#{1,6})\\s+(.*?)\\s*");
  private static final Pattern SEPARATOR_CELL = Pattern.compile(":?-+:?");
  private static final Pattern LONG_SEPARATOR_CELL = Pattern.compile(":?-{3,}:?");
  private static final Pattern CODE_SPAN = Pattern.compile("`([^`]+)`");
  // A fence is three or more backticks or tildes; the info string of a backtick fence holds no
  // backtick.
  private static final Pattern FENCE_OPEN = Pattern.compile("\\s*(`{3,}|~{3,})(.*)");
  private static final Pattern LIST_ITEM = Pattern.compile("(?:[-*+]|\\d{1,9}[.)])(?:\\s.*)?");
  private static final int CODE_INDENT = 4;

  private final String path;
  private final List<String> lines;
  private final List<Boolean> fenced;
  // The 0-based line of each opening fence, with the 0-based line that closes it, or the number of
  // lines when the file ends first.
  private final SortedMap<Integer, Integer> closings;

  /// Parses the text of a markdown file. The path only names that text in findings.
  public Markdown(String path, String text) {
    this.path = path;
    this.lines = text.lines().toList();

    var inside = new ArrayList<Boolean>();
    var closings = new TreeMap<Integer, Integer>();
    String marker = null;
    int opened = -1;
    for (int i = 0; i < lines.size(); i++) {
      String line = lines.get(i);
      // The opening and closing fence lines belong to the block they delimit.
      inside.add(true);
      if (marker == null) {
        marker = opening(i);
        opened = i;
        if (marker == null) {
          inside.set(i, false);
        }
      } else if (closes(line, marker)) {
        closings.put(opened, i);
        marker = null;
      }
    }
    if (marker != null) {
      closings.put(opened, lines.size());
    }

    this.fenced = List.copyOf(inside);
    this.closings = Collections.unmodifiableSortedMap(closings);
  }

  // The run that opens a fence on this 0-based line, or null when none does. A line indented as
  // code is no fence, since the indentation makes it part of the code block.
  private String opening(int index) {
    String marker = openingMarker(lines.get(index));
    return marker != null && !indentedCode(index + 1) ? marker : null;
  }

  // The run of backticks or tildes that opens a fence on this line, or null when none does.
  private static String openingMarker(String line) {
    Matcher matcher = FENCE_OPEN.matcher(line);
    if (!matcher.matches() || matcher.group(1).charAt(0) == '`' && matcher.group(2).contains("`")) {
      return null;
    }
    return matcher.group(1);
  }

  // A closing fence is a run of the opening character at least as long as the opening run, and
  // nothing else but spaces, so a shorter run inside a longer fence is part of its text.
  private static boolean closes(String line, String marker) {
    String text = line.strip();
    return text.length() >= marker.length() && text.chars().allMatch(c -> c == marker.charAt(0));
  }

  /// The repository-relative path findings name.
  public String path() {
    return path;
  }

  /// A finding at a line of this file, or at line 0 for the file as a whole.
  public Finding finding(int line, String message) {
    return new Finding(path, line, message);
  }

  /// The whole file as a range.
  public Range all() {
    return new Range(1, lines.size() + 1);
  }

  /// Every heading outside fenced blocks, in file order.
  public List<Heading> headings() {
    var headings = new ArrayList<Heading>();
    for (int i = 0; i < lines.size(); i++) {
      Matcher matcher = HEADING.matcher(lines.get(i));
      if (!fenced.get(i) && matcher.matches()) {
        headings.add(new Heading(i + 1, matcher.group(1).length(), matcher.group(2)));
      }
    }

    return List.copyOf(headings);
  }

  /// The first heading with exactly this level and text.
  public Optional<Heading> heading(int level, String text) {
    return headings().stream().filter(h -> h.level() == level && h.text().equals(text)).findFirst();
  }

  /// The lines a heading governs, up to the next heading of the same or a higher level.
  public Range section(Heading heading) {
    int end = lines.size() + 1;
    for (Heading next : headings()) {
      if (next.line() > heading.line() && next.level() <= heading.level()) {
        end = next.line();
        break;
      }
    }

    return new Range(heading.line() + 1, end);
  }

  /// The tables in a range: a header row, a separator row, then body rows.
  public List<Table> tables(Range range) {
    var tables = new ArrayList<Table>();
    int i = range.from();
    while (i < range.to()) {
      if (!isTableLine(i)) {
        i++;
        continue;
      }

      int start = i;
      while (i < range.to() && isTableLine(i)) {
        i++;
      }
      tableAt(start, i).ifPresent(tables::add);
    }
    return List.copyOf(tables);
  }

  /// The line right after a table when it is text. A table is to be followed by a blank line, a
  /// heading or a fence, or by the end of the file, so none of those is returned.
  public Optional<Line> textAfter(Table table) {
    int last =
        table.rows().isEmpty()
            ? table.line() + 1
            : table.rows().get(table.rows().size() - 1).line();
    int next = last + 1;
    if (next > lines.size()) {
      return Optional.empty();
    }

    // A table in a block quote swallows the line after it whether or not the line carries the
    // quote marker, since a line of text continues the quote's paragraph without one.
    String text = text(next);
    String content = unquote(text);
    boolean opens = (quoteDepth(text) > 0 ? openingMarker(content) : opening(next - 1)) != null;
    if (content.isBlank() || HEADING.matcher(content).matches() || opens) {
      return Optional.empty();
    }
    return Optional.of(new Line(next, text));
  }

  /// The body rows of a table that are the separator row of another table, which the table took for
  /// rows because the blank line between the two was lost. A row of three or more dashes in each
  /// cell is one, and so is a row written without spaces, such as `|-|-|`; a row of single dashes
  /// with spaces is a value. A table of one column has none, since a lone `---` in it is a value.
  public List<Row> joinedSeparators(Table table) {
    if (table.header().size() < 2) {
      return List.of();
    }
    return table.rows().stream().filter(this::isJoinedSeparator).toList();
  }

  private boolean isJoinedSeparator(Row row) {
    if (row.cells().isEmpty()
        || !row.cells().stream().allMatch(c -> SEPARATOR_CELL.matcher(c).matches())) {
      return false;
    }
    boolean long3 = row.cells().stream().allMatch(c -> LONG_SEPARATOR_CELL.matcher(c).matches());
    boolean compact = content(row.line()).strip().chars().noneMatch(Character::isWhitespace);
    return long3 || compact;
  }

  /// The fenced blocks that open in a range.
  public List<Block> blocks(Range range) {
    var blocks = new ArrayList<Block>();
    for (var fence : closings.entrySet()) {
      int open = fence.getKey() + 1;
      if (!range.contains(open)) {
        continue;
      }

      var body = new ArrayList<String>();
      for (int line = open + 1; line <= fence.getValue() && line <= lines.size(); line++) {
        body.add(text(line));
      }
      String marker = openingMarker(text(open));
      blocks.add(
          new Block(
              open, text(open).strip().substring(marker.length()).strip(), List.copyOf(body)));
    }
    return List.copyOf(blocks);
  }

  /// Every line as written, with its number.
  public List<Line> lines() {
    var all = new ArrayList<Line>();
    for (int i = 0; i < lines.size(); i++) {
      all.add(new Line(i + 1, lines.get(i)));
    }
    return List.copyOf(all);
  }

  /// Every line outside fenced blocks with its code spans removed, so that text quoted as code is
  /// never read as a definition.
  public List<Line> prose() {
    var prose = new ArrayList<Line>();
    for (int i = 0; i < lines.size(); i++) {
      if (!fenced.get(i)) {
        prose.add(new Line(i + 1, CODE_SPAN.matcher(lines.get(i)).replaceAll("")));
      }
    }
    return List.copyOf(prose);
  }

  /// The content of a cell that is exactly one code span.
  public static Optional<String> codeSpan(String cell) {
    Matcher matcher = CODE_SPAN.matcher(cell.strip());
    return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
  }

  private String text(int line) {
    return lines.get(line - 1);
  }

  private boolean isTableLine(int line) {
    return line <= lines.size()
        && !fenced.get(line - 1)
        && !indentedCode(line)
        && content(line).strip().startsWith("|");
  }

  // The line without the block quote markers in front of it.
  private String content(int line) {
    return unquote(text(line));
  }

  private static String unquote(String line) {
    String rest = line.stripLeading();
    if (!rest.startsWith(">")) {
      return line;
    }
    while (rest.startsWith(">")) {
      rest = rest.substring(1);
      if (rest.startsWith(" ")) {
        rest = rest.substring(1);
      }
    }
    return rest;
  }

  // How many block quotes the line is in.
  private static int quoteDepth(String line) {
    int depth = 0;
    String rest = line.stripLeading();
    while (rest.startsWith(">")) {
      depth++;
      rest = rest.substring(1).stripLeading();
    }
    return depth;
  }

  // A line indented by four columns is code unless it continues a list item, which is the nearest
  // line above that is not indented at all, skipping blank and indented ones.
  private boolean indentedCode(int line) {
    if (indent(text(line)) < CODE_INDENT) {
      return false;
    }

    for (int above = line - 1; above >= 1; above--) {
      String text = text(above);
      if (!text.isBlank() && indent(text) == 0) {
        return !LIST_ITEM.matcher(text).matches();
      }
    }
    return true;
  }

  private static int indent(String line) {
    int columns = 0;
    for (char c : line.toCharArray()) {
      if (c == ' ') {
        columns++;
      } else if (c == '\t') {
        columns += CODE_INDENT;
      } else {
        break;
      }
    }
    return columns;
  }

  private Optional<Table> tableAt(int start, int end) {
    if (end - start < 2
        || !cells(content(start + 1)).stream().allMatch(c -> SEPARATOR_CELL.matcher(c).matches())) {
      return Optional.empty();
    }

    var rows = new ArrayList<Row>();
    for (int line = start + 2; line < end; line++) {
      rows.add(new Row(line, cells(content(line))));
    }
    return Optional.of(new Table(start, cells(content(start)), List.copyOf(rows)));
  }

  // Splits a table line on its unescaped pipes outside code spans, dropping the outer pipes.
  private static List<String> cells(String line) {
    String row = line.strip();
    var cells = new ArrayList<String>();
    var cell = new StringBuilder();
    boolean code = false;

    for (int i = 1; i < row.length(); i++) {
      char c = row.charAt(i);
      if (c == '`') {
        code = !code;
      }
      if (c == '|' && !code && row.charAt(i - 1) != '\\') {
        cells.add(cell.toString().strip());
        cell.setLength(0);
      } else {
        cell.append(c);
      }
    }

    if (!cell.toString().isBlank()) {
      cells.add(cell.toString().strip());
    }
    return List.copyOf(cells);
  }

  /// A heading: its line, its level (the number of `#`) and its text.
  public record Heading(int line, int level, String text) {}

  /// Lines `from` (inclusive) to `to` (exclusive), 1-based.
  public record Range(int from, int to) {
    /// Whether a 1-based line lies in the range.
    public boolean contains(int line) {
      return line >= from && line < to;
    }
  }

  /// A line of prose with its 1-based number.
  public record Line(int line, String text) {}

  /// A table: the line of its header, the header's cells and its body rows.
  public record Table(int line, List<String> header, List<Row> rows) {
    /// The index of the column with exactly this header.
    public OptionalInt column(String name) {
      int index = header.indexOf(name);
      return index < 0 ? OptionalInt.empty() : OptionalInt.of(index);
    }
  }

  /// A table body row.
  public record Row(int line, List<String> cells) {
    /// The cell in a column, empty when the row is short.
    public String cell(int column) {
      return column < cells.size() ? cells.get(column) : "";
    }
  }

  /// A fenced block: the line of its opening fence, its info string and its body lines.
  public record Block(int line, String info, List<String> body) {
    /// The first non-blank body line, stripped: the diagram type of a Mermaid block, if present.
    public Optional<String> kind() {
      return body.stream().map(String::strip).filter(l -> !l.isEmpty()).findFirst();
    }

    /// The file line of a body line.
    public int lineOf(int bodyIndex) {
      return line + 1 + bodyIndex;
    }
  }
}
