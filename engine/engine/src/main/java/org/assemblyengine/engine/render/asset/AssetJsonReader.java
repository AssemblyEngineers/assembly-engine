package org.assemblyengine.engine.render.asset;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;

/// A recursive descent reader of one JSON text (RFC 8259) into [AssetJson], refusing a name twice
/// in one object. It is the reader of [AssetJson#parse], which turns a refusal into a file that
/// gives no assets.
final class AssetJsonReader {
  private static final int HEX_RADIX = 16;
  private static final int HEX_DIGITS = 4;

  private final String text;
  private int at;

  AssetJsonReader(String text) {
    this.text = text;
  }

  /// Reads the whole text as one value with only whitespace around it.
  Reading<AssetJson> document() {
    try {
      return new Reading.Accepted<>(readDocument());
    } catch (Abort e) {
      return new Reading.Refused<>(e.refusal());
    }
  }

  /// Reads the value and requires the whole document to be consumed.
  private AssetJson readDocument() {
    skipWhitespace();
    AssetJson value = value(0);

    skipWhitespace();
    if (at != text.length()) {
      throw refusal("text follows the value");
    }
    return value;
  }

  /// Reads the value at the current place, given how many containers enclose it.
  private AssetJson value(int enclosing) {
    if (at >= text.length()) {
      throw refusal("a value is missing at the end");
    }

    return switch (text.charAt(at)) {
      case '{' -> object(enclosing + 1);
      case '[' -> array(enclosing + 1);
      case '"' -> new AssetJson.Str(string());
      case 't' -> literal("true", new AssetJson.Bool(true));
      case 'f' -> literal("false", new AssetJson.Bool(false));
      case 'n' -> literal("null", new AssetJson.Null());
      default -> number();
    };
  }

  /// Reads an object in file order, refusing a name that appears twice in it.
  private AssetJson object(int level) {
    requireLevel(level);
    at++;
    var members = new LinkedHashMap<String, AssetJson>();

    skipWhitespace();
    if (accept('}')) {
      return new AssetJson.Obj(members);
    }

    do {
      skipWhitespace();
      if (at >= text.length() || text.charAt(at) != '"') {
        throw refusal("a name is missing");
      }
      String name = string();

      skipWhitespace();
      expect(':');
      skipWhitespace();

      if (members.put(name, value(level)) != null) {
        throw refusal("the name " + name + " appears twice in one object");
      }

      skipWhitespace();
    } while (accept(','));

    expect('}');
    return new AssetJson.Obj(members);
  }

  /// Reads an array.
  private AssetJson array(int level) {
    requireLevel(level);
    at++;
    var items = new ArrayList<AssetJson>();

    skipWhitespace();
    if (accept(']')) {
      return new AssetJson.Arr(items);
    }

    do {
      skipWhitespace();
      items.add(value(level));
      skipWhitespace();
    } while (accept(','));

    expect(']');
    return new AssetJson.Arr(items);
  }

  private void requireLevel(int level) {
    if (level > AssetJson.MAX_DEPTH) {
      throw refusal("nested deeper than " + AssetJson.MAX_DEPTH);
    }
  }

  /// Reads a string from its opening quote, refusing a raw control character.
  private String string() {
    at++;
    var chars = new StringBuilder();

    while (at < text.length()) {
      char c = text.charAt(at++);
      if (c == '"') {
        return chars.toString();
      }
      if (c < ' ') {
        throw refusal("a string holds a raw control character");
      }
      chars.append(c == '\\' ? escape() : c);
    }

    throw refusal("a string is not closed");
  }

  /// Reads the escape after a reverse solidus, any of those RFC 8259 allows.
  private char escape() {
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
  private char unicodeEscape() {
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
  /// takes fullwidth digits, which JSON does not.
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
  private AssetJson literal(String word, AssetJson value) {
    if (!text.startsWith(word, at)) {
      throw refusal("not a value");
    }
    at += word.length();
    return value;
  }

  /// Reads a number by the production of RFC 8259 section 6: no plus sign, no leading zero, and
  /// digits on both sides of the point.
  private AssetJson number() {
    int start = at;
    accept('-');
    if (!accept('0')) {
      digits("not a value");
    }
    if (accept('.')) {
      digits("a fraction needs a digit");
    }
    if (accept('e') || accept('E')) {
      if (!accept('+')) {
        accept('-');
      }
      digits("an exponent needs a digit");
    }

    String lexeme = text.substring(start, at);
    return new AssetJson.Num(lexeme);
  }

  /// Moves past one or more digits, refusing with this reason when there is none.
  private void digits(String missing) {
    if (!atDigit()) {
      throw refusal(missing);
    }

    while (atDigit()) {
      at++;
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

  private void expect(char c) {
    if (!accept(c)) {
      throw refusal("'" + c + "' is missing");
    }
  }

  private Abort refusal(String reason) {
    return new Abort(new Refusal(Cause.INVALID_MEMBERS, reason + " at index " + at));
  }
}
