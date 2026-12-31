package org.assemblyengine.build.reference;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

/// What the language contract says about reading a site, as far as a check can compute it from the
/// grammar alone: which files a site reads, each file's syntax findings, and each file's canonical
/// form. The fixture check uses it to hold the fixtures to the contract.
public final class Language {
  static final String SITE_FILE = "site.ae";

  private static final int NESTING_LIMIT = 64;
  private static final int LINE_LIMIT = 120;
  public static final int MAX_NUMBER_DIGITS = 256;

  private final Ebnf grammar;

  /// A reading of the language by a grammar that defines `file`.
  public Language(Ebnf grammar) {
    if (!grammar.defines("file")) {
      throw new IllegalArgumentException("the grammar does not define the symbol file");
    }

    this.grammar = grammar;
  }

  /// A syntax finding: `AE1001` with a cause, at a place.
  public record Syntax(String path, int line, int column, String cause) {
    /// The finding as a line of a fixture's `findings.txt`.
    public String entry() {
      return "AE1001 " + cause + " " + path + " " + line + ":" + column;
    }
  }

  /// A file of a site: its path, its text as code points when it is UTF-8, and its parse tree when
  /// it matches the grammar.
  public record Source(String path, int[] text, Optional<Ebnf.Symbol> tree) {}

  /// A source and the syntax findings produced while reading it.
  public record Reading(Source source, List<Syntax> findings) {
    public Reading {
      findings = List.copyOf(findings);
    }
  }

  /// The files a site reads, given the path of every regular file under it relative to the site:
  /// `site.ae` when it exists, then every design file in code point order.
  public static List<String> files(Collection<String> paths) {
    return files(paths, List.of());
  }

  /// The files a site reads as [#files(Collection)] gives them, with the design files of each
  /// library whose directory, relative to the site, `libraries` lists among the design files: under
  /// the directory, and a design file relative to it or its `site.ae`.
  public static List<String> files(Collection<String> paths, Collection<String> libraries) {
    var files = new ArrayList<String>();
    if (paths.contains(SITE_FILE)) {
      files.add(SITE_FILE);
    }

    paths.stream()
        .filter(path ->
            isDesignFile(path)
                || libraries.stream().anyMatch(library -> isLibraryFile(library, path)))
        .sorted(ReferenceJson::compareCodePoints)
        .forEach(files::add);

    return List.copyOf(files);
  }

  private static boolean isLibraryFile(String library, String path) {
    if (!path.startsWith(library + "/")) {
      return false;
    }

    String relative = path.substring(library.length() + 1);
    return relative.equals(SITE_FILE) || isDesignFile(relative);
  }

  private static boolean isDesignFile(String path) {
    if (!path.endsWith(".ae") || path.equals(SITE_FILE) || path.startsWith("data/")) {
      return false;
    }

    String[] parts = path.split("/");
    for (int i = 0; i < parts.length - 1; i++) {
      if (parts[i].startsWith(".")) {
        return false;
      }
    }

    return true;
  }

  /// Reads one file with its syntax findings: invalid encoding, a file that does not match the
  /// grammar or nests too deep, and an integer outside the signed 64-bit range.
  public Reading read(String path, byte[] bytes) {
    CharsetDecoder decoder =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);

    String decoded;
    try {
      decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      int[] prefix = validPrefix(bytes);
      int[] place = place(prefix, prefix.length);
      return new Reading(
          new Source(path, prefix, Optional.empty()),
          List.of(new Syntax(path, place[0], place[1], "invalid_encoding")));
    }

    int[] text = decoded.codePoints().toArray();
    Ebnf.Match match = grammar.match("file", text);
    // The grammar does not bound the nesting. A file gets one grammar finding, the first, so the
    // text is looked at only as far as the grammar reads it.
    OptionalInt deep = tooDeep(text, match.tree().isPresent() ? text.length : match.farthest());
    if (deep.isPresent()) {
      int[] place = place(text, deep.getAsInt());
      return new Reading(
          new Source(path, text, Optional.empty()),
          List.of(new Syntax(path, place[0], place[1], "nested_too_deep")));
    }
    if (match.tree().isEmpty()) {
      int[] place = place(text, match.farthest());
      return new Reading(
          new Source(path, text, Optional.empty()),
          List.of(
              new Syntax(
                  path,
                  place[0],
                  place[1],
                  match.farthest() == text.length ? "unexpected_end" : "unexpected_character")));
    }

    var findings = new ArrayList<Syntax>();
    for (Ebnf.Symbol integer : all(match.tree().get(), "Integer")) {
      var value = new BigInteger(spelling(text, integer));
      if (value.compareTo(ReferenceJson.MIN) < 0 || value.compareTo(ReferenceJson.MAX) > 0) {
        int[] place = place(text, integer.start());
        findings.add(new Syntax(path, place[0], place[1], "integer_out_of_range"));
      }
    }

    return new Reading(new Source(path, text, match.tree()), findings);
  }

  // The index of the first bracket or brace before `end` that opens a list or a record nested more
  // than 64 deep. The text before `end` is the start of a valid file, so what is open at any place
  // in it is a block's record and the lists and records inside it.
  private static OptionalInt tooDeep(int[] text, int end) {
    int open = 0;
    for (int i = 0; i < end; i++) {
      switch (text[i]) {
        case '"' -> i = closingQuote(text, i, end);
        case '#' -> {
          while (i + 1 < end && text[i + 1] != '\n') {
            i++;
          }
        }
        case '{', '[' -> {
          if (open > NESTING_LIMIT) {
            return OptionalInt.of(i);
          }
          open++;
        }
        case '}', ']' -> open--;
        default -> {}
      }
    }
    return OptionalInt.empty();
  }

  // The index of the quote that ends the string whose first quote is at `start`, or `end` when
  // none before it does.
  private static int closingQuote(int[] text, int start, int end) {
    int i = start + 1;
    while (i < end && text[i] != '"') {
      i += text[i] == '\\' ? 2 : 1;
    }
    return Math.min(i, end);
  }

  /// The canonical form of a file that matches the grammar.
  public static String canonical(Source source) {
    Ebnf.Symbol file = source.tree().orElseThrow();
    var out = new StringBuilder();

    List<Ebnf.Symbol> items = items(file);
    for (int i = 0; i < items.size(); i++) {
      Ebnf.Symbol item = items.get(i);
      if (item.name().equals("Comment")) {
        out.append(comment(source.text(), item)).append('\n');
        continue;
      }

      block(source.text(), item, out);
      if (i < items.size() - 1) {
        out.append('\n');
      }
    }

    return out.toString();
  }

  /// The line and column, from 1, of a code point index; the index after the last code point is the
  /// end of the file.
  public static int[] place(int[] text, int index) {
    int line = 1;
    int lineStart = 0;
    for (int i = 0; i < index; i++) {
      if (text[i] == '\n') {
        line++;
        lineStart = i + 1;
      }
    }
    return new int[] {line, index - lineStart + 1};
  }

  /// The text a node spans.
  public static String spelling(int[] text, Ebnf.Node node) {
    return new String(text, node.start(), node.end() - node.start());
  }

  // The code points of the longest prefix that is valid UTF-8, so a finding's column counts the
  // characters before the first bad byte.
  private static int[] validPrefix(byte[] bytes) {
    for (int end = bytes.length; end >= 0; end--) {
      try {
        String prefix =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes, 0, end))
                .toString();
        return prefix.codePoints().toArray();
      } catch (CharacterCodingException e) {
        continue;
      }
    }

    return new int[0];
  }

  private static void block(int[] text, Ebnf.Symbol block, StringBuilder out) {
    out.append(header(text, block));
    record(text, block.first("record"), 0, out);
  }

  private static String header(int[] text, Ebnf.Symbol block) {
    List<Ebnf.Symbol> names = block.all("Name");
    return spelling(text, names.get(0)) + " " + spelling(text, names.get(1)) + " ";
  }

  private static void nestedBlock(int[] text, Ebnf.Symbol block, int depth, StringBuilder out) {
    String header = header(text, block);
    Ebnf.Symbol body = block.first("record");
    Optional<String> line = inlineRecord(text, body).map(value -> header + value);
    if (line.isPresent()
        && 2 * depth + line.get().codePointCount(0, line.get().length()) <= LINE_LIMIT) {
      out.append(line.get()).append('\n');
    } else {
      out.append(header);
      record(text, body, depth, out);
    }
  }

  private static Optional<String> inlineRecord(int[] text, Ebnf.Symbol record) {
    var members = new ArrayList<String>();
    for (Ebnf.Symbol item : items(record)) {
      if (!item.name().equals("member")) {
        return Optional.empty();
      }
      Ebnf.Symbol value = (Ebnf.Symbol) item.first("value").children().getFirst();
      Optional<String> inline =
          switch (value.name()) {
            case "record" -> inlineRecord(text, value);
            case "list" -> inlineList(text, listLayout(value));
            default -> Optional.of(canonicalNumber(value.name(), spelling(text, value)));
          };
      if (inline.isEmpty()) {
        return Optional.empty();
      }
      members.add(spelling(text, item.first("Name")) + " = " + inline.get());
    }
    return Optional.of(members.isEmpty() ? "{}" : "{ " + String.join(" ", members) + " }");
  }

  private static void record(int[] text, Ebnf.Symbol record, int depth, StringBuilder out) {
    List<Ebnf.Symbol> items = items(record);
    if (items.isEmpty()) {
      out.append("{}\n");
      return;
    }

    out.append("{\n");
    for (Ebnf.Symbol item : items) {
      indent(depth + 1, out);
      if (item.name().equals("Comment")) {
        out.append(comment(text, item)).append('\n');
      } else if (item.name().equals("block")) {
        nestedBlock(text, item, depth + 1, out);
      } else {
        member(text, item, depth + 1, out);
      }
    }
    indent(depth, out);
    out.append("}\n");
  }

  private static void member(int[] text, Ebnf.Symbol member, int depth, StringBuilder out) {
    out.append(spelling(text, member.first("Name"))).append(" = ");
    Ebnf.Symbol value = (Ebnf.Symbol) member.first("value").children().getFirst();
    switch (value.name()) {
      case "record" -> record(text, value, depth, out);
      case "list" -> list(text, value, depth, out);
      default -> out.append(canonicalNumber(value.name(), spelling(text, value))).append('\n');
    }
  }

  /// Decimals keep one digit after the point. Fractions keep their form in lowest terms. Numbers
  /// exceeding the digit limit and fractions with zero denominators keep their spelling.
  public static String canonicalNumber(String kind, String spelling) {
    if (!kind.equals("Decimal") && !kind.equals("Fraction")) return spelling;
    int mark = spelling.indexOf(kind.equals("Decimal") ? '.' : '/');
    int sign = spelling.startsWith("-") ? 1 : 0;
    if (mark - sign > MAX_NUMBER_DIGITS || spelling.length() - mark - 1 > MAX_NUMBER_DIGITS) {
      return spelling;
    }
    if (kind.equals("Decimal")) {
      int end = spelling.length();
      while (end > mark + 2 && spelling.charAt(end - 1) == '0') {
        end--;
      }
      return spelling.substring(0, end);
    }
    var denominator = new BigInteger(spelling.substring(mark + 1));
    if (denominator.signum() == 0) return spelling;
    var numerator = new BigInteger(spelling.substring(0, mark));
    var divisor = numerator.gcd(denominator);
    return numerator.divide(divisor) + "/" + denominator.divide(divisor);
  }

  // A list that holds a record or a comment is written one item to a line, with a comment on a line
  // of its own after the comma of the item before it, and any other on one line.
  private static void list(int[] text, Ebnf.Symbol list, int depth, StringBuilder out) {
    List<Ebnf.Symbol> layout = listLayout(list);
    Optional<String> inline = inlineList(text, layout);
    if (inline.isPresent()) {
      out.append(inline.get()).append('\n');
      return;
    }

    int last = -1;
    for (int i = 0; i < layout.size(); i++) {
      if (!layout.get(i).name().equals("Comment")) {
        last = i;
      }
    }

    out.append("[\n");
    for (int i = 0; i < layout.size(); i++) {
      Ebnf.Symbol entry = layout.get(i);
      indent(depth + 1, out);
      if (entry.name().equals("Comment")) {
        out.append(comment(text, entry)).append('\n');
        continue;
      }

      String written =
          entry.name().equals("record") ? recordText(text, entry, depth + 1) : oneLine(text, entry);
      out.append(written).append(i < last ? "," : "").append('\n');
    }
    indent(depth, out);
    out.append("]\n");
  }

  private static Optional<String> inlineList(int[] text, List<Ebnf.Symbol> layout) {
    if (layout.stream().anyMatch(entry -> !entry.name().equals("listItem"))) {
      return Optional.empty();
    }
    List<String> values = layout.stream().map(item -> oneLine(text, item)).toList();
    return Optional.of("[" + String.join(", ", values) + "]");
  }

  private static String recordText(int[] text, Ebnf.Symbol record, int depth) {
    var written = new StringBuilder();
    record(text, record, depth, written);
    return written.substring(0, written.length() - 1);
  }

  private static String oneLine(int[] text, Ebnf.Symbol item) {
    if (!item.all("scalar").isEmpty()) {
      return spelling(text, item.first("scalar"));
    }

    List<String> scalars =
        item.first("scalarList").all("scalar").stream().map(s -> spelling(text, s)).toList();
    return "[" + String.join(", ", scalars) + "]";
  }

  /// The items of a list, each a `listItem` or a `record`, and the comments between them, in the
  /// order of the text and at the list's own level.
  public static List<Ebnf.Symbol> listLayout(Ebnf.Symbol list) {
    var found = new ArrayList<Ebnf.Symbol>();
    gather(list, found);
    return List.copyOf(found);
  }

  private static void gather(Ebnf.Symbol container, List<Ebnf.Symbol> found) {
    for (Ebnf.Node child : container.children()) {
      if (!(child instanceof Ebnf.Symbol symbol)) {
        continue;
      }

      switch (symbol.name()) {
        case "Gap" -> found.addAll(symbol.all("Comment"));
        case "scalarItems", "recordItems" -> gather(symbol, found);
        case "listItem", "record" -> found.add(symbol);
        default -> {}
      }
    }
  }

  // The blocks or members of a file or record, with the comments between them, in order.
  private static List<Ebnf.Symbol> items(Ebnf.Symbol container) {
    var items = new ArrayList<Ebnf.Symbol>();
    for (Ebnf.Node child : container.children()) {
      if (!(child instanceof Ebnf.Symbol symbol)) {
        continue;
      }

      switch (symbol.name()) {
        case "Gap" -> items.addAll(symbol.all("Comment"));
        case "block", "member", "Comment" -> items.add(symbol);
        default -> {}
      }
    }

    return List.copyOf(items);
  }

  private static String comment(int[] text, Ebnf.Symbol comment) {
    // Only spaces and tabs, the layout the grammar lets a comment end with.
    String spelling = spelling(text, comment);
    int end = spelling.length();
    while (end > 0 && (spelling.charAt(end - 1) == ' ' || spelling.charAt(end - 1) == '\t')) {
      end--;
    }
    return spelling.substring(0, end);
  }

  private static void indent(int depth, StringBuilder out) {
    out.append("  ".repeat(depth));
  }

  /// Every match of a rule in a tree, in the order of the text.
  public static List<Ebnf.Symbol> all(Ebnf.Symbol tree, String rule) {
    var found = new ArrayList<Ebnf.Symbol>();
    var pending = new ArrayDeque<Ebnf.Symbol>();
    pending.push(tree);
    while (!pending.isEmpty()) {
      Ebnf.Symbol symbol = pending.pop();
      if (symbol.name().equals(rule)) {
        found.add(symbol);
      }
      List<Ebnf.Node> children = symbol.children();
      for (int i = children.size() - 1; i >= 0; i--) {
        if (children.get(i) instanceof Ebnf.Symbol child) {
          pending.push(child);
        }
      }
    }

    return List.copyOf(found);
  }
}
