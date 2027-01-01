package org.assemblyengine.canonical.json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/// A parser for the JSON text of a value in any layout (RFC 8259), applying the rules a [JsonValue]
/// keeps as it goes. It knows nothing of canonical form: the reader compares bytes afterwards.
///
/// A number with a fraction or an exponent is refused even when it denotes a whole number, and the
/// nesting limit is checked before descending, so deep input cannot overflow the stack.
final class Parser {
  private static final int HEX_RADIX = 16;
  private static final int HEX_DIGITS = 4;

  /// A refusal inside the parser, turned into a [ReadResult.Refused] at the reader's edge.
  static final class Refusal extends Exception {
    private static final long serialVersionUID = 1L;

    private final String reason;

    Refusal(String reason) {
      super(reason);
      this.reason = reason;
    }

    Refusal(String reason, Throwable cause) {
      super(reason, cause);
      this.reason = reason;
    }

    /// What was wrong with the text.
    String reason() {
      return reason;
    }
  }

  private final String text;
  private final Consumer<String> duplicateMember;
  private String rootMember = "";
  private int at;

  Parser(String text, Consumer<String> duplicateMember) {
    this.text = text;
    this.duplicateMember = duplicateMember;
  }

  /// Parses the whole text as one value with only whitespace around it.
  JsonValue document() throws Refusal {
    skipWhitespace();

    JsonValue value = value(0);

    skipWhitespace();
    if (at != text.length()) {
      throw refusal("text follows the value");
    }
    return value;
  }

  /// Reads the value at the current place, given how many containers enclose it. The nesting level
  /// of a container counts those around it and itself.
  private JsonValue value(int enclosing) throws Refusal {
    if (at >= text.length()) {
      throw refusal("a value is missing at the end");
    }
    return switch (text.charAt(at)) {
      case '{' -> object(enclosing + 1);
      case '[' -> array(enclosing + 1);
      case '"' -> new JsonString(string());
      case 't' -> literal("true", JsonBoolean.TRUE);
      case 'f' -> literal("false", JsonBoolean.FALSE);
      case 'n' -> literal("null", JsonNull.NULL);
      default -> integer();
    };
  }

  /// Reads an object, refusing a duplicate key.
  private JsonValue object(int level) throws Refusal {
    requireLevel(level);
    at++;
    var members = new LinkedHashMap<String, JsonValue>();
    skipWhitespace();

    if (accept('}')) {
      return new JsonObject(members);
    }
    do {
      skipWhitespace();
      int keyAt = at;
      if (at >= text.length() || text.charAt(at) != '"') {
        throw refusal("a key is missing");
      }
      String key = string();
      if (level == 1) rootMember = key;

      skipWhitespace();
      expect(':');
      skipWhitespace();
      if (members.put(key, value(level)) != null) {
        duplicateMember.accept(rootMember);
        throw new Refusal("the key at index " + keyAt + " appears twice in one object");
      }
      skipWhitespace();
    } while (accept(','));

    expect('}');
    return new JsonObject(members);
  }

  /// Reads an array.
  private JsonValue array(int level) throws Refusal {
    requireLevel(level);
    at++;
    var elements = new ArrayList<JsonValue>();
    skipWhitespace();

    if (accept(']')) {
      return new JsonArray(elements);
    }
    do {
      skipWhitespace();
      elements.add(value(level));
      skipWhitespace();
    } while (accept(','));

    expect(']');
    return new JsonArray(elements);
  }

  private void requireLevel(int level) throws Refusal {
    if (level > JsonValue.MAX_DEPTH) {
      throw refusal("nested deeper than " + JsonValue.MAX_DEPTH);
    }
  }

  /// Reads a string's code points. A lone surrogate can only come from an escape, as the decoded
  /// bytes hold none, and it is refused because a string cannot hold one.
  private String string() throws Refusal {
    at++;
    var chars = new StringBuilder();
    while (at < text.length()) {
      char c = text.charAt(at++);
      if (c == '"') {
        String string = chars.toString();
        if (JsonString.loneSurrogate(string).isPresent()) {
          throw refusal("a string holds a lone surrogate");
        }
        return string;
      }
      if (c < ' ') {
        throw refusal("a string holds a raw control character");
      }
      chars.append(c == '\\' ? escape() : c);
    }
    throw refusal("a string is not closed");
  }

  /// Reads the escape after a reverse solidus, any of those RFC 8259 allows.
  private char escape() throws Refusal {
    if (at >= text.length()) {
      throw refusal("an escape is cut off");
    }
    char escape = text.charAt(at++);
    return switch (escape) {
      case '"', '\\', '/' -> escape;
      case 'b' -> '\b';
      case 'f' -> '\f';
      case 'n' -> '\n';
      case 'r' -> '\r';
      case 't' -> '\t';
      case 'u' -> unicodeEscape();
      default -> throw refusal("not an escape");
    };
  }

  /// Reads the four hexadecimal digits of a unicode escape, in either case.
  private char unicodeEscape() throws Refusal {
    if (at + HEX_DIGITS > text.length()) {
      throw refusal("a \\u escape is cut off");
    }
    int code = 0;
    for (int i = 0; i < HEX_DIGITS; i++) {
      int digit = hexDigit(text.charAt(at + i));
      if (digit < 0) {
        throw refusal("a \\u escape needs four hexadecimal digits");
      }
      code = code * HEX_RADIX + digit;
    }
    at += HEX_DIGITS;
    return (char) code;
  }

  /// The value of an ASCII hexadecimal digit, or -1. `Character.digit` is not used because it also
  /// takes fullwidth digits.
  private static int hexDigit(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    if (c >= 'A' && c <= 'F') {
      return c - 'A' + 10;
    }
    return -1;
  }

  /// Reads `true`, `false` or `null`.
  private JsonValue literal(String word, JsonValue value) throws Refusal {
    if (!text.startsWith(word, at)) {
      throw refusal("not a value");
    }
    at += word.length();
    return value;
  }

  /// Reads an integer within the signed 64-bit range. A zero is complete by itself, so the digit
  /// after a leading zero is left for the enclosing production, which refuses it.
  private JsonValue integer() throws Refusal {
    int start = at;
    accept('-');
    if (!accept('0')) {
      if (!atDigit()) {
        throw refusal("not a value");
      }
      while (atDigit()) {
        at++;
      }
    }
    if (accept('.') || accept('e') || accept('E')) {
      throw refusal("a number with a fraction or an exponent is not a value");
    }

    try {
      return JsonInteger.of(Long.parseLong(text, start, at, 10));
    } catch (NumberFormatException e) {
      String lexeme = text.substring(start, at);
      throw new Refusal("the integer " + lexeme + " is outside the signed 64-bit range", e);
    }
  }

  private boolean atDigit() {
    return at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9';
  }

  private void skipWhitespace() {
    while (at < text.length() && " \t\n\r".indexOf(text.charAt(at)) >= 0) {
      at++;
    }
  }

  /// Moves past the char when it is next, and says whether it was.
  private boolean accept(char c) {
    if (at < text.length() && text.charAt(at) == c) {
      at++;
      return true;
    }
    return false;
  }

  private void expect(char c) throws Refusal {
    if (!accept(c)) {
      throw refusal("'" + c + "' is missing");
    }
  }

  private Refusal refusal(String reason) {
    return new Refusal(reason + " at index " + at);
  }
}
