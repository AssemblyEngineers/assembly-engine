package org.assemblyengine.build.reference;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/// A grammar written in W3C EBNF, the notation of XML 1.0 (Fifth Edition), and a recognizer that
/// matches text against it. The recognizer follows every alternative, so it accepts exactly the
/// language the grammar describes, and it reports how far the text is a prefix of some sentence,
/// which is where a syntax finding is placed.
///
/// The reader supports what the language grammar uses: rules, alternatives, sequences, grouping,
/// `?`, `*`, `+`, quoted strings, `#xN` characters and character classes. It refuses the `A - B`
/// exclusion and any other notation rather than reading it wrongly.
public final class Ebnf {
  private final Map<String, Expr> rules;

  private Ebnf(Map<String, Expr> rules) {
    this.rules = rules;
  }

  /// Reads a grammar, failing with a message that names the line of the first problem.
  public static Ebnf read(String text) {
    var rules = new Reader(text).rules();

    for (var rule : rules.entrySet()) {
      checkReferences(rule.getKey(), rule.getValue(), rules);
    }

    return new Ebnf(Map.copyOf(rules));
  }

  /// Whether the grammar defines a symbol.
  boolean defines(String symbol) {
    return rules.containsKey(symbol);
  }

  /// Matches the whole of a text, given as code points, against a symbol.
  Match match(String symbol, int[] text) {
    if (!rules.containsKey(symbol)) {
      throw new IllegalArgumentException("the grammar does not define " + symbol);
    }

    var matcher = new Matcher(text);
    Optional<Node> tree = Optional.ofNullable(matcher.ref(symbol, 0).get(text.length));
    return new Match(tree.map(Symbol.class::cast), matcher.farthest);
  }

  private static void checkReferences(String rule, Expr expr, Map<String, Expr> rules) {
    switch (expr) {
      case Ref(String name) -> {
        if (!rules.containsKey(name)) {
          throw new IllegalArgumentException(
              "rule " + rule + " refers to " + name + ", which is not defined");
        }
      }
      case Seq(List<Expr> items) -> items.forEach(e -> checkReferences(rule, e, rules));
      case Alt(List<Expr> options) -> options.forEach(e -> checkReferences(rule, e, rules));
      case Repeat(Expr item, int _, boolean _) -> checkReferences(rule, item, rules);
      case Text _, Chars _ -> {}
    }
  }

  /// The result of matching a text: its parse tree when the whole text matches, and the length of
  /// the longest prefix of the text that is a prefix of some sentence.
  record Match(Optional<Symbol> tree, int farthest) {}

  /// A node of a parse tree, spanning code points `start` (inclusive) to `end` (exclusive).
  public sealed interface Node permits Symbol, Leaf {
    /// The first code point the node spans.
    int start();

    /// The code point after the last one the node spans.
    int end();
  }

  /// A match of a rule, with the nodes its expression matched.
  public record Symbol(String name, int start, int end, List<Node> children) implements Node {
    /// The children that are matches of a rule with this name, in order.
    public List<Symbol> all(String rule) {
      return children.stream()
          .filter(c -> c instanceof Symbol s && s.name().equals(rule))
          .map(Symbol.class::cast)
          .toList();
    }

    /// The first child that is a match of a rule with this name.
    public Symbol first(String rule) {
      return all(rule).getFirst();
    }
  }

  /// A match of a quoted string, a character or a character class.
  record Leaf(int start, int end) implements Node {}

  private sealed interface Expr permits Ref, Text, Chars, Seq, Alt, Repeat {}

  private record Ref(String name) implements Expr {}

  private record Text(List<Integer> codePoints) implements Expr {}

  private record Chars(boolean negated, List<Range> ranges) implements Expr {
    boolean accepts(int c) {
      return ranges.stream().anyMatch(r -> r.from() <= c && c <= r.to()) != negated;
    }
  }

  private record Range(int from, int to) {}

  private record Seq(List<Expr> items) implements Expr {}

  private record Alt(List<Expr> options) implements Expr {}

  private record Repeat(Expr item, int min, boolean many) implements Expr {}

  // Every way an expression matches from one position, keyed by where the match ends. Where
  // several derivations end at the same place, the first one found is kept: any of them proves the
  // text matches, and the grammar is written so that they agree on its tokens.
  private final class Matcher {
    private final int[] text;
    private final Map<String, Map<Integer, TreeMap<Integer, Node>>> memo = new LinkedHashMap<>();
    private final List<String> active = new ArrayList<>();
    private int farthest;

    Matcher(int[] text) {
      this.text = text;
    }

    TreeMap<Integer, Node> ref(String name, int position) {
      var byPosition = memo.computeIfAbsent(name, n -> new LinkedHashMap<>());
      var known = byPosition.get(position);
      if (known != null) {
        return known;
      }

      String key = name + "@" + position;
      if (active.contains(key)) {
        throw new IllegalStateException(
            "rule " + name + " is left-recursive, which the recognizer does not support");
      }
      active.add(key);
      var result = new TreeMap<Integer, Node>();
      for (var entry : match(rules.get(name), position).entrySet()) {
        result.put(entry.getKey(), new Symbol(name, position, entry.getKey(), entry.getValue()));
      }

      active.remove(key);
      byPosition.put(position, result);
      return result;
    }

    private TreeMap<Integer, List<Node>> match(Expr expr, int position) {
      return switch (expr) {
        case Ref(String name) -> {
          var result = new TreeMap<Integer, List<Node>>();
          ref(name, position).forEach((end, node) -> result.put(end, List.of(node)));
          yield result;
        }
        case Text(List<Integer> codePoints) -> text(codePoints, position);
        case Chars chars -> chars(chars, position);
        case Seq(List<Expr> items) -> sequence(items, position);
        case Alt(List<Expr> options) -> {
          var result = new TreeMap<Integer, List<Node>>();
          for (Expr option : options) {
            match(option, position).forEach(result::putIfAbsent);
          }
          yield result;
        }
        case Repeat repeat -> repeat(repeat, position);
      };
    }

    private TreeMap<Integer, List<Node>> text(List<Integer> codePoints, int position) {
      var result = new TreeMap<Integer, List<Node>>();
      reach(position);
      for (int i = 0; i < codePoints.size(); i++) {
        if (position + i >= text.length || text[position + i] != codePoints.get(i)) {
          return result;
        }
        reach(position + i + 1);
      }

      int end = position + codePoints.size();
      result.put(end, List.of(new Leaf(position, end)));
      return result;
    }

    private TreeMap<Integer, List<Node>> chars(Chars chars, int position) {
      var result = new TreeMap<Integer, List<Node>>();
      reach(position);
      if (position < text.length && chars.accepts(text[position])) {
        reach(position + 1);
        result.put(position + 1, List.of(new Leaf(position, position + 1)));
      }
      return result;
    }

    private TreeMap<Integer, List<Node>> sequence(List<Expr> items, int position) {
      var current = new TreeMap<Integer, List<Node>>();
      current.put(position, List.of());

      for (Expr item : items) {
        var next = new TreeMap<Integer, List<Node>>();
        for (var reached : current.entrySet()) {
          for (var step : match(item, reached.getKey()).entrySet()) {
            next.putIfAbsent(step.getKey(), concat(reached.getValue(), step.getValue()));
          }
        }
        current = next;
      }

      return current;
    }

    // Breadth first over the positions the item can reach, so a run of any length costs one match
    // per position rather than one per derivation.
    private TreeMap<Integer, List<Node>> repeat(Repeat repeat, int position) {
      var reached = new TreeMap<Integer, List<Node>>();
      var pending = new ArrayDeque<Integer>();
      boolean emptyIteration = false;
      reached.put(position, List.of());
      pending.add(position);

      while (!pending.isEmpty()) {
        int from = pending.poll();
        for (var step : match(repeat.item(), from).entrySet()) {
          if (step.getKey() == from) {
            emptyIteration |= from == position;
            continue;
          }

          if (!reached.containsKey(step.getKey())) {
            reached.put(step.getKey(), concat(reached.get(from), step.getValue()));
            if (repeat.many()) {
              pending.add(step.getKey());
            }
          }
        }

        if (!repeat.many()) {
          break;
        }
      }

      if (repeat.min() > 0 && !emptyIteration) {
        reached.remove(position);
      }

      return reached;
    }

    private void reach(int position) {
      farthest = Math.max(farthest, position);
    }
  }

  private static List<Node> concat(List<Node> first, List<Node> second) {
    var all = new ArrayList<Node>(first);
    all.addAll(second);
    return List.copyOf(all);
  }

  // A recursive-descent reader of the notation. Rules follow one another with no terminator, so a
  // rule's expression ends where a symbol followed by `::=` begins the next one.
  private static final class Reader {
    private final String text;
    private int position;

    Reader(String text) {
      this.text = text;
    }

    Map<String, Expr> rules() {
      var rules = new LinkedHashMap<String, Expr>();
      skipLayout();
      while (position < text.length()) {
        int line = line();
        String name = symbol();
        skipLayout();
        expect("::=");
        Expr expr = alternatives();
        if (rules.put(name, expr) != null) {
          throw failure(line, "rule " + name + " is defined twice");
        }
        skipLayout();
      }

      if (rules.isEmpty()) {
        throw failure(1, "the grammar has no rules");
      }
      return rules;
    }

    private Expr alternatives() {
      var options = new ArrayList<Expr>();
      options.add(sequence());
      skipLayout();
      while (peek('|')) {
        position++;
        options.add(sequence());
        skipLayout();
      }

      return options.size() == 1 ? options.getFirst() : new Alt(List.copyOf(options));
    }

    private Expr sequence() {
      var items = new ArrayList<Expr>();
      skipLayout();
      while (position < text.length() && !peek('|') && !peek(')') && !atRuleStart()) {
        items.add(postfix());
        skipLayout();
      }

      if (items.isEmpty()) {
        throw failure(line(), "an expression is empty");
      }
      return items.size() == 1 ? items.getFirst() : new Seq(List.copyOf(items));
    }

    private Expr postfix() {
      Expr primary = primary();
      while (position < text.length()) {
        char c = text.charAt(position);
        if (c == '?') {
          primary = new Repeat(primary, 0, false);
        } else if (c == '*') {
          primary = new Repeat(primary, 0, true);
        } else if (c == '+') {
          primary = new Repeat(primary, 1, true);
        } else {
          break;
        }
        position++;
      }
      return primary;
    }

    private Expr primary() {
      char c = text.charAt(position);
      if (c == '(') {
        position++;
        Expr inner = alternatives();
        skipLayout();
        expect(")");
        return inner;
      }
      if (c == '\'' || c == '"') {
        return quoted(c);
      }
      if (c == '[') {
        return charClass();
      }
      if (text.startsWith("#x", position)) {
        int point = hex();
        return new Chars(false, List.of(new Range(point, point)));
      }
      if (c == '-') {
        throw failure(line(), "the `A - B` exclusion is not supported by this reader");
      }
      if (isSymbolStart(c)) {
        return new Ref(symbol());
      }
      throw failure(line(), "unexpected `" + c + "`");
    }

    private Expr quoted(char quote) {
      int line = line();
      int end = text.indexOf(quote, position + 1);
      if (end < 0) {
        throw failure(line, "a quoted string is not closed");
      }
      String literal = text.substring(position + 1, end);
      if (literal.isEmpty()) {
        throw failure(line, "a quoted string is empty");
      }
      position = end + 1;
      return new Text(literal.codePoints().boxed().toList());
    }

    private Expr charClass() {
      int line = line();
      position++;
      boolean negated = peek('^');
      if (negated) {
        position++;
      }
      var ranges = new ArrayList<Range>();

      while (position < text.length() && !peek(']')) {
        int from = classChar();
        int to = from;
        if (peek('-') && position + 1 < text.length() && text.charAt(position + 1) != ']') {
          position++;
          to = classChar();
        }
        if (to < from) {
          throw failure(line, "a character range runs backwards");
        }
        ranges.add(new Range(from, to));
      }

      if (position >= text.length()) {
        throw failure(line, "a character class is not closed");
      }
      position++;
      if (ranges.isEmpty()) {
        throw failure(line, "a character class is empty");
      }
      return new Chars(negated, List.copyOf(ranges));
    }

    private int classChar() {
      if (text.startsWith("#x", position)) {
        return hex();
      }
      int point = text.codePointAt(position);
      position += Character.charCount(point);
      return point;
    }

    private int hex() {
      int start = position + 2;
      int end = start;
      while (end < text.length() && Character.digit(text.charAt(end), 16) >= 0) {
        end++;
      }

      if (end == start) {
        throw failure(line(), "`#x` is not followed by hex digits");
      }
      position = end;
      return Integer.parseInt(text.substring(start, end), 16);
    }

    private String symbol() {
      int start = position;
      if (position >= text.length() || !isSymbolStart(text.charAt(position))) {
        throw failure(line(), "a rule must start with a symbol");
      }

      while (position < text.length() && isSymbolPart(text.charAt(position))) {
        position++;
      }
      return text.substring(start, position);
    }

    private boolean atRuleStart() {
      if (!isSymbolStart(text.charAt(position))) {
        return false;
      }
      int saved = position;
      symbol();
      skipLayout();
      boolean rule = text.startsWith("::=", position);
      position = saved;
      return rule;
    }

    private void expect(String token) {
      if (!text.startsWith(token, position)) {
        throw failure(line(), "expected `" + token + "`");
      }
      position += token.length();
    }

    private boolean peek(char c) {
      return position < text.length() && text.charAt(position) == c;
    }

    private void skipLayout() {
      while (position < text.length()) {
        if (Character.isWhitespace(text.charAt(position))) {
          position++;
        } else if (text.startsWith("/*", position)) {
          int end = text.indexOf("*/", position + 2);
          if (end < 0) {
            throw failure(line(), "a comment is not closed");
          }
          position = end + 2;
        } else {
          return;
        }
      }
    }

    private int line() {
      return (int)
              text.substring(0, Math.min(position, text.length()))
                  .chars()
                  .filter(c -> c == '\n')
                  .count()
          + 1;
    }

    private static boolean isSymbolStart(char c) {
      return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isSymbolPart(char c) {
      return isSymbolStart(c) || (c >= '0' && c <= '9') || c == '-' || c == '.';
    }

    private static IllegalArgumentException failure(int line, String message) {
      return new IllegalArgumentException("line " + line + ": " + message);
    }
  }
}
