package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.engine.editor.EditorResult;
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
      Token kind,
      Token name,
      int open,
      int end,
      boolean complete,
      List<Member> members,
      List<Block> children) {}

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
      Token kind = tokens.get(at);
      if (!header(tokens, at)) {
        at++;
        continue;
      }

      // A block still open at the next header ends there. The search for its closer stops there
      // too, or headers without an end would each search the rest of the file.
      int header = matched ? tokens.size() : nextHeader(tokens, at + 3, words(kinds, kind));
      int close = closing(tokens, at + 2, header);
      if (close == -1 && header < tokens.size()) {
        blocks.add(block(tokens, at, header, tokens.get(header).start(), -1, 0));
        at = header;
        continue;
      }
      int recovery = close < -1 ? -close - 2 : tokens.size();
      int limit = close < 0 ? recovery : close;
      int end =
          close < -1
              ? tokens.get(recovery).end()
              : close < 0 ? source.length() : tokens.get(close).end();
      blocks.add(block(tokens, at, limit, end, close, 0));
      at = close < -1 ? recovery + 1 : close < 0 ? tokens.size() : close + 1;
    }

    return new Document(source, all, List.copyOf(blocks));
  }

  /// Collect all possible child headers, including those that require another block as parent.
  private static Set<String> words(List<EditorResult.Kind> kinds, Token kind) {
    var words = new java.util.LinkedHashSet<String>();
    for (var declaration : kinds) {
      if (declaration.name().equals(kind.spelling())) {
        declaration.nestedBlocks().forEach(word -> words.add(word.word().text()));
      }
    }
    return words;
  }

  /// A declared child word continues the current block, including in an unfinished body.
  private static int nextHeader(List<Token> tokens, int start, Set<String> words) {
    for (int i = start; i + 2 < tokens.size(); i++) {
      if (header(tokens, i) && !words.contains(tokens.get(i).spelling())) return i;
    }
    return tokens.size();
  }

  private static boolean header(List<Token> tokens, int at) {
    return tokens.get(at).kind() == Tokens.Kind.NAME
        && tokens.get(at + 1).kind() == Tokens.Kind.NAME
        && tokens.get(at + 2).spelling().equals("{");
  }

  /// Keep separate member lists at every level. A child ending at the recovery boundary is
  /// incomplete even when its parent later gets another header.
  private static Block block(List<Token> tokens, int at, int limit, int end, int close, int depth) {
    var children = new ArrayList<Block>();
    for (int index = at + 3; index + 2 < limit && depth < Parser.NESTING_LIMIT; index++) {
      String spelling = tokens.get(index).spelling();
      if (spelling.equals("[") || spelling.equals("{")) {
        int valueEnd = closing(tokens, index, limit);
        index = valueEnd < 0 ? limit : valueEnd;
        continue;
      }
      if (!header(tokens, index)) continue;
      int childClose = closing(tokens, index + 2, limit);
      int childEnd = childClose < 0 ? end : tokens.get(childClose).end();
      int childLimit = childClose < 0 ? limit : childClose;
      children.add(block(tokens, index, childLimit, childEnd, childClose, depth + 1));
      index = childLimit;
    }
    return new Block(
        tokens.get(at),
        tokens.get(at + 1),
        tokens.get(at + 2).start(),
        end,
        close >= 0,
        members(tokens, at + 3, limit),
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
      if (at + 2 < limit && header(tokens, at)) {
        int close = closing(tokens, at + 2, limit);
        at = close < 0 ? limit : close + 1;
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
}
