package org.assemblyengine.engine.language.syntax;

import java.util.ArrayList;
import java.util.List;

/// Tokens from the valid UTF-8 prefix of a source, including incomplete strings.
public final class Tokens {
  private Tokens() {}

  /// A token's category.
  public enum Kind {
    NAME,
    PLACEHOLDER,
    INTEGER,
    /// A decimal or a fraction, each one token from its first digit or minus sign to its last
    /// digit.
    NUMBER,
    STRING,
    PUNCTUATION,
    COMMENT,
    OTHER
  }

  /// The half-open code-point range and exact spelling of a token.
  public record Token(Kind kind, int start, int end, String spelling) {}

  /// Scans without producing findings. Layout is omitted, while comments are retained.
  public static List<Token> scan(SourceText source) {
    var tokens = new ArrayList<Token>();
    int pos = 0;
    while (pos < source.length()) {
      int c = source.at(pos);
      if (c == ' ' || c == '\t' || c == '\r' || c == '\n') {
        pos++;
        continue;
      }

      Kind kind = kind(c);
      if (c == '$' && Parser.isNameStart(source.at(pos + 1))) {
        kind = Kind.PLACEHOLDER;
      }
      int end = end(source, pos, kind);
      String spelling = source.spelling(pos, end);
      if (kind == Kind.INTEGER && (spelling.contains(".") || spelling.contains("/"))) {
        kind = Kind.NUMBER;
      }
      tokens.add(new Token(kind, pos, end, spelling));
      pos = end;
    }
    return List.copyOf(tokens);
  }

  /// Classifies the first code point of a token.
  private static Kind kind(int c) {
    if (c >= 'a' && c <= 'z') return Kind.NAME;
    if ((c >= '0' && c <= '9') || c == '-') return Kind.INTEGER;
    if (c == '"') return Kind.STRING;
    if (c == '#') return Kind.COMMENT;
    if (c == '{' || c == '}' || c == '[' || c == ']' || c == '(' || c == ')' || c == '='
        || c == ',') {
      return Kind.PUNCTUATION;
    }
    return Kind.OTHER;
  }

  /// Finds the end of a token, stopping an incomplete string at invalid input.
  private static int end(SourceText source, int start, Kind kind) {
    int pos = start + 1;
    switch (kind) {
      case PLACEHOLDER -> {
        while (Parser.isNameChar(source.at(pos))) pos++;
      }
      case NAME -> {
        while (Parser.isNameChar(source.at(pos))) pos++;
        if (source.at(pos) == '.' && Parser.isNameStart(source.at(pos + 1))) {
          pos++;
          while (Parser.isNameChar(source.at(pos))) pos++;
        }
      }
      case INTEGER -> {
        while (isDigit(source.at(pos))) pos++;
        // A point or a slash that a digit follows continues the token, as a decimal or a fraction.
        if ((source.at(pos) == '.' || source.at(pos) == '/') && isDigit(source.at(pos + 1))) {
          pos++;
          while (isDigit(source.at(pos))) pos++;
        }
      }
      case STRING -> {
        while (pos < source.length()) {
          int next = source.at(pos);
          if (next == '"') return pos + 1;
          if (next == '\\' && (source.at(pos + 1) == '"' || source.at(pos + 1) == '\\')) {
            pos += 2;
          } else if (Parser.isStringChar(next)) {
            pos++;
          } else {
            break;
          }
        }
      }
      case COMMENT -> {
        while (Parser.isCommentChar(source.at(pos))) pos++;
      }
      case PUNCTUATION, OTHER, NUMBER -> {}
    }
    return pos;
  }

  private static boolean isDigit(int c) {
    return c >= '0' && c <= '9';
  }
}
