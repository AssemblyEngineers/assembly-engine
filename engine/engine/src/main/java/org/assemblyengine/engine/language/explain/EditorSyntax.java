package org.assemblyengine.engine.language.explain;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Tokens;
import org.assemblyengine.engine.language.syntax.Tokens.Token;
import org.assemblyengine.engine.language.syntax.Utf8;

/// Recovers top-level headers and body members without reporting syntax findings.
final class EditorSyntax {
  /// The value starts just after the equals sign, even when it has no tokens yet.
  record Member(Token name, int valueStart, List<Token> value) {}

  /// A recovered header and body, with its complete or open-ended range.
  record Block(Token kind, Token name, int open, int end, boolean complete, List<Member> members) {}

  /// The source and its recovered tokens and blocks.
  record Document(SourceText source, List<Token> tokens, List<Block> blocks) {}

  private EditorSyntax() {}

  /// Scans the decoded source prefix and recovers complete headers and available members.
  static Document read(String path, byte[] bytes) {
    SourceText source = Utf8.decode(path, bytes).source();
    List<Token> all = Tokens.scan(source);
    List<Token> tokens = all.stream().filter(token -> token.kind() != Tokens.Kind.COMMENT).toList();

    var blocks = new ArrayList<Block>();
    int at = 0;
    while (at + 2 < tokens.size()) {
      Token kind = tokens.get(at);
      Token name = tokens.get(at + 1);
      if (kind.kind() != Tokens.Kind.NAME
          || name.kind() != Tokens.Kind.NAME
          || !tokens.get(at + 2).spelling().equals("{")) {
        at++;
        continue;
      }

      int close = closing(tokens, at + 2);
      int recovery = close < -1 ? -close - 2 : tokens.size();
      int limit = close < 0 ? recovery : close;
      int header = nextHeader(tokens, at + 3, limit);
      if (header < limit) {
        blocks.add(
            new Block(
                kind,
                name,
                tokens.get(at + 2).start(),
                tokens.get(header).start(),
                false,
                members(tokens, at + 3, header)));
        at = header;
        continue;
      }
      int end =
          close < -1
              ? tokens.get(recovery).end()
              : close < 0 ? source.length() : tokens.get(close).end();
      blocks.add(
          new Block(
              kind,
              name,
              tokens.get(at + 2).start(),
              end,
              close >= 0,
              members(tokens, at + 3, limit)));
      at = close < -1 ? recovery + 1 : close < 0 ? tokens.size() : close + 1;
    }

    return new Document(source, all, List.copyOf(blocks));
  }

  /// A header cannot occur within a well-formed record or list value.
  private static int nextHeader(List<Token> tokens, int start, int limit) {
    for (int i = start; i + 2 < limit; i++) {
      if (tokens.get(i).kind() == Tokens.Kind.NAME
          && tokens.get(i + 1).kind() == Tokens.Kind.NAME
          && tokens.get(i + 2).spelling().equals("{")) return i;
    }
    return limit;
  }

  /// Finds a matching delimiter, or encodes a mismatch as its negated index minus two.
  private static int closing(List<Token> tokens, int open) {
    var openers = new ArrayList<String>();
    for (int i = open; i < tokens.size(); i++) {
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

  /// Reads members at the block's outermost body level, including an unfinished value.
  private static List<Member> members(List<Token> tokens, int at, int limit) {
    var members = new ArrayList<Member>();
    while (at < limit) {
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
          int close = closing(tokens, value);
          end = close < 0 || close >= limit ? limit : close + 1;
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
