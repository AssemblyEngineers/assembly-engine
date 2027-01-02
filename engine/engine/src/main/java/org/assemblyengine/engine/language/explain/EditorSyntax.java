package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.explain.EditorHeaders.Header;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.assemblyengine.engine.language.syntax.Utf8;

/// Recovers top-level headers and body members without reporting syntax findings.
final class EditorSyntax {
  /// The value starts just after the equals sign, even when it has no tokens yet.
  record Member(Token name, int valueStart, List<Token> value) {}

  /// A recovered header and body, with its complete or open-ended range.
  record Block(
      Header header,
      int open,
      int end,
      boolean complete,
      List<Member> members,
      List<Block> children,
      Optional<Block> row) {
    /// An ordinary written block has no selected row.
    Block(
        Header header,
        int open,
        int end,
        boolean complete,
        List<Member> members,
        List<Block> children) {
      this(header, open, end, complete, members, children, Optional.empty());
    }

    Token kind() {
      return header.kind();
    }

    Token name() {
      return row.map(Block::name).orElse(header.name());
    }

    /// The identity can be longer than the token at which it is declared.
    String instanceName() {
      return row.map(r -> header.name().spelling() + "_" + r.name().spelling())
          .orElse(header.name().spelling());
    }

    int start() {
      return row.map(Block::start).orElse(header.keyword().orElse(kind()).start());
    }

    /// Project one row without copying the common body for every name in the file.
    private Block instance(Block child) {
      return new Block(
          header,
          child.open(),
          child.end(),
          child.complete(),
          members,
          children,
          Optional.of(child));
    }

    /// Only a call can contribute separate instances.
    boolean hasRows() {
      return row.isEmpty()
          && !header.definition()
          && header.call().isPresent()
          && children.stream().anyMatch(child -> child.header().row());
    }

    List<Block> instances() {
      if (!hasRows()) return List.of(this);
      return children.stream().filter(child -> child.header().row()).map(this::instance).toList();
    }

    /// Select the row under the cursor, or the common block between rows.
    Block at(int offset) {
      if (!hasRows()) return this;
      return children.stream()
          .filter(child -> child.header().row() && child.start() <= offset)
          .filter(child -> offset < child.end() || (!child.complete() && offset == child.end()))
          .findFirst()
          .map(this::instance)
          .orElse(this);
    }

    /// Keep source order for cursor queries even if a common member follows a row.
    @Override
    public List<Member> members() {
      if (row.isEmpty()) return members;
      return Stream.concat(members.stream(), row.orElseThrow().members().stream())
          .sorted(Comparator.comparingInt(member -> member.name().start()))
          .toList();
    }

    @Override
    public List<Block> children() {
      if (row.isEmpty()) return children;
      return Stream.concat(
              children.stream().filter(child -> !child.header().row()),
              row.orElseThrow().children().stream())
          .sorted(Comparator.comparingInt(Block::start))
          .toList();
    }
  }

  /// The source and its recovered tokens and blocks.
  record Document(SourceText source, List<Token> tokens, List<Block> blocks) {}

  private EditorSyntax() {}

  /// The first item that passes a test which, once an item passes it, every later item passes. It
  /// is found by halving, since a file is asked where something is once for each of its findings.
  /// Tokens, blocks and the members of a block are each in source order and none ends past the next
  /// one's start, so a test of where an item ends is such a test.
  static <T> Optional<T> firstPassing(List<T> items, Predicate<T> test) {
    int index = firstIndex(items, test);
    return index == items.size() ? Optional.empty() : Optional.of(items.get(index));
  }

  /// The index [#firstPassing] finds its item at, or the size of the list when none passes.
  static <T> int firstIndex(List<T> items, Predicate<T> test) {
    int low = 0;
    int high = items.size();
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (test.test(items.get(middle))) high = middle;
      else low = middle + 1;
    }
    return low;
  }

  /// Scans the decoded source prefix and recovers complete headers and available members.
  static Document read(String path, byte[] bytes) {
    return read(path, bytes, List.of());
  }

  /// Recover declared nested headers even before their closing braces have been typed.
  static Document read(String path, byte[] bytes, List<EditorResult.Kind> kinds) {
    SourceText source = Utf8.decode(path, bytes).source();
    List<Token> all = Tokens.scan(source);
    List<Token> tokens = all.stream().filter(token -> token.kind() != Tokens.Kind.COMMENT).toList();
    // In a complete file the braces determine the scope even for a word the kind does not accept.
    // Only an unfinished file needs to recover a subsequent header.
    boolean matched = Parser.parseDesign(source) instanceof Parser.Result.Matched;

    var blocks = new ArrayList<Block>();
    int at = 0;
    while (at + 2 < tokens.size()) {
      if (!EditorHeaders.starts(tokens, at)) {
        at++;
        continue;
      }
      var head = EditorHeaders.read(tokens, at, tokens.size(), source.length());
      int open = head.next();
      if (!EditorHeaders.is(tokens, open, "{")) {
        blocks.add(bodyless(tokens, head, source.length()));
        at = open;
        continue;
      }
      // A block still open at the next header ends there. The search for its closer stops there
      // too, or headers without an end would each search the rest of the file.
      int header =
          matched ? tokens.size() : nextHeader(source, tokens, open + 1, words(kinds, head.kind()));
      int close = closing(tokens, open, header);
      if (close == -1 && header < tokens.size()) {
        blocks.add(block(tokens, head, header, tokens.get(header).start(), -1, 0));
        at = header;
        continue;
      }
      int recovery = close < -1 ? -close - 2 : tokens.size();
      int limit = close < 0 ? recovery : close;
      int end =
          close < -1
              ? tokens.get(recovery).end()
              : close < 0 ? source.length() : tokens.get(close).end();
      blocks.add(block(tokens, head, limit, end, close, 0));
      at = close < -1 ? recovery + 1 : close < 0 ? tokens.size() : close + 1;
    }

    return new Document(source, all, List.copyOf(blocks));
  }

  /// A finished call ends at its last token. An unfinished one owns the gap until recovery.
  private static Block bodyless(List<Token> tokens, Header head, int end) {
    boolean complete =
        head.call()
            .filter(call ->
                call.name().isPresent()
                    && call.arguments().map(EditorHeaders.Parameters::complete).orElse(true))
            .isPresent();
    if (complete) end = tokens.get(head.next() - 1).end();
    else if (head.next() < tokens.size()) end = tokens.get(head.next()).start();
    return new Block(head, end, end, complete, List.of(), List.of());
  }

  /// Collect all possible child headers, including those that require another block as parent.
  private static Set<String> words(List<EditorResult.Kind> kinds, Token kind) {
    var words = new java.util.LinkedHashSet<String>();
    for (var declaration : kinds) {
      if (declaration.name().equals(kind.spelling())
          || declaration.nestedBlocks().stream()
              .anyMatch(word -> word.word().text().equals(kind.spelling()))) {
        declaration.nestedBlocks().forEach(word -> words.add(word.word().text()));
      }
    }
    return words;
  }

  /// A declared child word continues the current block, including in an unfinished body.
  private static int nextHeader(
      SourceText source, List<Token> tokens, int start, Set<String> words) {
    for (int i = start; i + 2 < tokens.size(); i++) {
      if (EditorHeaders.starts(tokens, i)
          && !memberValue(source, tokens, i)
          && !tokens.get(i).spelling().equals("each")
          && !words.contains(tokens.get(i).spelling())) return i;
    }
    return tokens.size();
  }

  /// A word followed by another assignment on its line is the preceding member's value.
  private static boolean memberValue(SourceText source, List<Token> tokens, int index) {
    return EditorHeaders.is(tokens, index - 1, "=")
        && EditorHeaders.is(tokens, index + 2, "=")
        && source.lineColumn(tokens.get(index - 1).end()).line()
            == source.lineColumn(tokens.get(index).start()).line();
  }

  /// Keep separate member lists at every level. A child ending at the recovery boundary is
  /// incomplete even when its parent later gets another header.
  private static Block block(
      List<Token> tokens, Header head, int limit, int end, int close, int depth) {
    var children = new ArrayList<Block>();
    for (int index = head.next() + 1; index + 2 < limit && depth < Parser.NESTING_LIMIT; index++) {
      String spelling = tokens.get(index).spelling();
      if (spelling.equals("[") || spelling.equals("{")) {
        int valueEnd = closing(tokens, index, limit);
        index = valueEnd < 0 ? limit : valueEnd;
        continue;
      }
      if (EditorHeaders.is(tokens, index - 1, "=") || !EditorHeaders.starts(tokens, index))
        continue;
      var child = EditorHeaders.read(tokens, index, limit, end);
      if (child.next() >= limit || !EditorHeaders.is(tokens, child.next(), "{")) {
        children.add(bodyless(tokens, child, end));
        index = child.next() - 1;
        continue;
      }
      int childClose = closing(tokens, child.next(), limit);
      int childEnd = childClose < 0 ? end : tokens.get(childClose).end();
      int childLimit = childClose < 0 ? limit : childClose;
      children.add(block(tokens, child, childLimit, childEnd, childClose, depth + 1));
      index = childLimit;
    }
    return new Block(
        head,
        tokens.get(head.next()).start(),
        end,
        close >= 0,
        members(tokens, head.next() + 1, limit),
        List.copyOf(children));
  }

  /// Finds a matching delimiter before the limit, or encodes a mismatch as its negated index minus
  /// two. A delimiter still open at the limit gives -1.
  static int closing(List<Token> tokens, int open, int limit) {
    var openers = new ArrayList<String>();
    for (int i = open; i < limit; i++) {
      String text = tokens.get(i).spelling();
      if (text.equals("{") || text.equals("[")) openers.add(text);
      if (text.equals("}") || text.equals("]")) {
        String expected = text.equals("}") ? "{" : "[";
        if (openers.isEmpty() || !openers.getLast().equals(expected)) return -i - 2;
        openers.removeLast();
        if (openers.isEmpty()) return i;
      }
    }
    return -1;
  }

  /// Reads members at one level of a block's or a record's body, including an unfinished value.
  static List<Member> members(List<Token> tokens, int at, int limit) {
    var members = new ArrayList<Member>();
    while (at < limit) {
      if (at + 2 < limit && EditorHeaders.starts(tokens, at)) {
        at = skipChild(tokens, at, limit);
        continue;
      }
      Token name = tokens.get(at);
      if (name.kind() != Tokens.Kind.NAME
          || at + 1 >= limit
          || !tokens.get(at + 1).spelling().equals("=")) {
        at++;
        continue;
      }

      int value = at + 2;
      int end = value;
      if (value < limit
          && !(value + 1 < limit
              && tokens.get(value).kind() == Tokens.Kind.NAME
              && tokens.get(value + 1).spelling().equals("="))) {
        String first = tokens.get(value).spelling();
        if (first.equals("{") || first.equals("[")) {
          int close = closing(tokens, value, limit);
          end = close < 0 ? limit : close + 1;
        } else {
          end = value + 1;
        }
      }
      members.add(
          new Member(name, tokens.get(at + 1).end(), List.copyOf(tokens.subList(value, end))));
      at = Math.max(end, value);
    }

    return List.copyOf(members);
  }

  /// Skip a nested header and any body before looking for the parent's next member.
  private static int skipChild(List<Token> tokens, int at, int limit) {
    int open = EditorHeaders.read(tokens, at, limit, tokens.get(limit - 1).end()).next();
    if (open >= limit || !EditorHeaders.is(tokens, open, "{")) return open;
    int close = closing(tokens, open, limit);
    return close < 0 ? limit : close + 1;
  }
}
