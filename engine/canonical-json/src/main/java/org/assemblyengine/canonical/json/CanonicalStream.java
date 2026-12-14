package org.assemblyengine.canonical.json;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/// A reader of canonical JSON that hands out one token at a time and builds no tree, for bytes too
/// large to hold as a [JsonValue].
///
/// It accepts exactly the bytes [CanonicalJson#read] accepts, by checking the canonical form of
/// each token as it goes instead of writing the value back. The form it enforces:
///
/// - No whitespace anywhere.
/// - The keys of an object are strictly ascending in code point order, so none repeats.
/// - A string escapes only the quotation mark, the reverse solidus and the code points below
///   U+0020. The five with a short escape (`\b`, `\t`, `\n`, `\f`, `\r`) are written with it, and
///   the rest as a reverse solidus, `u`, two zeros and two lowercase hexadecimal digits. Every
///   other code point is written as itself, so the solidus is never escaped.
/// - An integer is `0`, or an optional `-` and a digit from 1 to 9 and any more digits, within the
///   signed 64-bit range. `-0` and a leading zero are refused, and so are a fraction and an
///   exponent.
/// - Containers nest no deeper than [JsonValue#MAX_DEPTH], checked before descending, so deep input
///   cannot overflow the stack.
/// - Nothing follows the value.
///
/// A refusal is thrown at the token that breaks the form, so a consumer that stops reading early
/// has not checked the rest; it keeps reading to the [Token#END] to know that the bytes are
/// canonical.
///
/// A consumer that needs the value of a small part, such as one cell of a large request, takes it
/// with [#value].
public final class CanonicalStream {
  /// What the reader found next.
  public enum Token {
    /// `{`.
    START_OBJECT,
    /// `}`.
    END_OBJECT,
    /// `[`.
    START_ARRAY,
    /// `]`.
    END_ARRAY,
    /// The key of an object member; its text is [CanonicalStream#string].
    KEY,
    /// A string value; its text is [CanonicalStream#string].
    STRING,
    /// An integer value; its number is [CanonicalStream#integer].
    INTEGER,
    /// `true`.
    TRUE,
    /// `false`.
    FALSE,
    /// `null`.
    NULL,
    /// The value is complete and nothing follows it.
    END
  }

  /// Bytes that are not canonical JSON.
  public static final class NotCanonical extends Exception {
    private static final long serialVersionUID = 1L;

    NotCanonical(String reason) {
      super(reason);
    }
  }

  // Where an open container is in its members. The array states sort after the object states, which
  // valueStarted relies on.
  private static final byte OBJECT_FIRST = 0;
  private static final byte OBJECT_NEXT = 1;
  private static final byte OBJECT_VALUE = 2;
  private static final byte ARRAY_FIRST = 3;
  private static final byte ARRAY_NEXT = 4;
  private static final int HEX_RADIX = 16;
  private static final int FIRST_PRINTABLE = 0x20;
  private static final int DECIMAL = 10;

  private final byte[] bytes;
  private final int end;
  private int at;
  private boolean topDone;
  private Token current = Token.END;

  // The open containers, innermost last: where each is in its members, and for an object the key
  // before the next one, which the next must follow in code point order.
  private final byte[] states = new byte[JsonValue.MAX_DEPTH + 1];
  private final String[] lastKeys = new String[JsonValue.MAX_DEPTH + 1];
  private int depth;

  // The text of the current string token, as a range of the bytes; a key is decoded when it is
  // read, to be ordered, and kept here.
  private int textFrom;
  private int textTo;
  private boolean escaped;
  private String keyText = "";
  private long number;

  /// A reader of bytes that are well-formed UTF-8, which [CanonicalJson#stream] has checked.
  CanonicalStream(byte[] bytes, int start, int end) {
    this.bytes = bytes;
    this.at = start;
    this.end = end;
  }

  /// The next token. Throws when the bytes up to and including it are not the start of canonical
  /// JSON.
  public Token next() throws NotCanonical {
    if (depth == 0) {
      if (!topDone) {
        return startValue();
      }
      if (at != end) {
        throw refusal("bytes follow the value");
      }
      current = Token.END;
      return current;
    }
    return switch (states[depth]) {
      case ARRAY_FIRST -> accept(']') ? close(Token.END_ARRAY) : startValue();
      case ARRAY_NEXT -> {
        if (accept(']')) {
          yield close(Token.END_ARRAY);
        }
        expect(',');
        yield startValue();
      }
      case OBJECT_FIRST -> accept('}') ? close(Token.END_OBJECT) : key();
      case OBJECT_NEXT -> {
        if (accept('}')) {
          yield close(Token.END_OBJECT);
        }
        expect(',');
        yield key();
      }
      default -> {
        expect(':');
        yield startValue();
      }
    };
  }

  /// The text of the current token, which is a [Token#KEY] or a [Token#STRING].
  public String string() {
    if (current == Token.KEY) {
      return keyText;
    }
    if (current != Token.STRING) {
      throw new IllegalStateException("the current token is " + current + ", not a string");
    }
    return decoded();
  }

  /// The number of the current token, which is an [Token#INTEGER].
  public long integer() {
    if (current != Token.INTEGER) {
      throw new IllegalStateException("the current token is " + current + ", not an integer");
    }
    return number;
  }

  /// The index in the bytes just past the current token. Canonical bytes hold no whitespace, so the
  /// bytes from a value's first token to the end of its last are exactly the canonical bytes of
  /// that value, which a consumer can fingerprint without writing the value again.
  public int offset() {
    return at;
  }

  /// The value that starts at the current token, which is read to its end: a scalar, or an array or
  /// object with everything in it. It builds a tree of that value, so it is for a part of the
  /// document that is small.
  public JsonValue value() throws NotCanonical {
    return switch (current) {
      case STRING -> new JsonString(string());
      case INTEGER -> new JsonInteger(number);
      case TRUE -> JsonBoolean.TRUE;
      case FALSE -> JsonBoolean.FALSE;
      case NULL -> JsonNull.NULL;
      case START_ARRAY -> arrayValue();
      case START_OBJECT -> objectValue();
      case KEY, END_ARRAY, END_OBJECT, END ->
          throw new IllegalStateException("no value starts at the current token " + current);
    };
  }

  /// The array that starts at the current token, read to its end.
  private JsonValue arrayValue() throws NotCanonical {
    var elements = new ArrayList<JsonValue>();
    for (Token token = next(); token != Token.END_ARRAY; token = next()) {
      elements.add(value());
    }
    return new JsonArray(elements);
  }

  /// The object that starts at the current token, read to its end.
  private JsonValue objectValue() throws NotCanonical {
    var members = new LinkedHashMap<String, JsonValue>();

    for (Token token = next(); token != Token.END_OBJECT; token = next()) {
      String key = string();
      next();
      members.put(key, value());
    }
    return new JsonObject(members);
  }

  /// Reads the value at the current place: a scalar, or the opening of a container.
  private Token startValue() throws NotCanonical {
    if (at >= end) {
      throw refusal("a value is missing at the end");
    }
    return switch (bytes[at]) {
      case '{' -> open(OBJECT_FIRST, Token.START_OBJECT);
      case '[' -> open(ARRAY_FIRST, Token.START_ARRAY);
      case '"' -> {
        scanString();
        yield scalar(Token.STRING);
      }
      case 't' -> literal("true", Token.TRUE);
      case 'f' -> literal("false", Token.FALSE);
      case 'n' -> literal("null", Token.NULL);
      default -> {
        number = integerValue();
        yield scalar(Token.INTEGER);
      }
    };
  }

  /// Opens a container, refusing one nested deeper than the limit before it descends, so that deep
  /// input cannot overflow the stack.
  private Token open(byte state, Token token) throws NotCanonical {
    if (depth + 1 > JsonValue.MAX_DEPTH) {
      throw refusal("nested deeper than " + JsonValue.MAX_DEPTH);
    }
    valueStarted();
    at++;
    depth++;
    states[depth] = state;
    current = token;
    return current;
  }

  /// Leaves the innermost container, whose closing bracket has been read.
  private Token close(Token token) {
    depth--;
    topDone = depth == 0;
    current = token;
    return current;
  }

  /// Ends a scalar value, which is the whole document when no container is open.
  private Token scalar(Token token) {
    valueStarted();
    topDone = depth == 0;
    current = token;
    return current;
  }

  /// A value begins in the innermost container, which then waits for a comma or its end.
  private void valueStarted() {
    if (depth > 0) {
      states[depth] = states[depth] >= ARRAY_FIRST ? ARRAY_NEXT : OBJECT_NEXT;
    }
  }

  /// Reads an object key, which must come after the one before it.
  private Token key() throws NotCanonical {
    if (at >= end || bytes[at] != '"') {
      throw refusal("a key is missing");
    }

    scanString();
    String key = decoded();

    boolean first = states[depth] == OBJECT_FIRST;
    if (!first && CodePointOrder.INSTANCE.compare(lastKeys[depth], key) >= 0) {
      throw refusal("a key is not after the key before it in code point order");
    }

    lastKeys[depth] = key;
    keyText = key;
    states[depth] = OBJECT_VALUE;
    current = Token.KEY;
    return current;
  }

  /// Moves over a string and checks it, leaving its bytes as the range of the current text. The
  /// bytes are well-formed UTF-8, so only the ASCII bytes need a look.
  private void scanString() throws NotCanonical {
    at++;
    textFrom = at;
    escaped = false;
    while (at < end) {
      int b = bytes[at++];
      if (b == '"') {
        textTo = at - 1;
        return;
      }
      if (b >= 0 && b < FIRST_PRINTABLE) {
        throw refusal("a string holds a raw control character");
      }
      if (b == '\\') {
        escaped = true;
        scanEscape();
      }
    }
    throw refusal("a string is not closed");
  }

  /// Checks the escape after a reverse solidus against the escapes the canonical form uses, which
  /// have one spelling for each code point they escape.
  private void scanEscape() throws NotCanonical {
    if (at >= end) {
      throw refusal("an escape is cut off");
    }
    switch (bytes[at++]) {
      case '"', '\\', 'b', 't', 'n', 'f', 'r' -> {}
      case 'u' -> {
        int code = unicodeEscape();
        if (code == '\b' || code == '\t' || code == '\n' || code == '\f' || code == '\r') {
          throw refusal("a \\u escape of a code point that has a short escape");
        }
      }
      default -> throw refusal("not an escape the canonical bytes use");
    }
  }

  /// Reads the four digits after the `u` of an escape: two zeros and two lowercase hexadecimal
  /// digits, a code point below U+0020.
  private int unicodeEscape() throws NotCanonical {
    boolean cutOff = end - at < 4;
    if (cutOff || bytes[at] != '0' || bytes[at + 1] != '0') {
      throw refusal("a \\u escape of a code point that the canonical bytes write unescaped");
    }
    int high = lowerHex(bytes[at + 2]);
    int low = lowerHex(bytes[at + 3]);
    int code = high * HEX_RADIX + low;
    if (high < 0 || low < 0 || code >= FIRST_PRINTABLE) {
      throw refusal("a \\u escape of a code point that the canonical bytes write unescaped");
    }
    at += 4;
    return code;
  }

  /// The value of a lowercase hexadecimal digit, or -1.
  private static int lowerHex(byte b) {
    if (b >= '0' && b <= '9') {
      return b - '0';
    }
    return b >= 'a' && b <= 'f' ? b - 'a' + DECIMAL : -1;
  }

  /// The text of the string just scanned, with its escapes decoded.
  private String decoded() {
    if (!escaped) {
      return new String(bytes, textFrom, textTo - textFrom, StandardCharsets.UTF_8);
    }

    byte[] text = new byte[textTo - textFrom];
    int length = 0;

    for (int i = textFrom; i < textTo; i++) {
      byte b = bytes[i];
      if (b != '\\') {
        text[length++] = b;
        continue;
      }

      byte escape = bytes[++i];
      if (escape == 'u') {
        text[length++] = (byte) (lowerHex(bytes[i + 3]) * HEX_RADIX + lowerHex(bytes[i + 4]));
        i += 4;
      } else {
        text[length++] = unescaped(escape);
      }
    }

    return new String(text, 0, length, StandardCharsets.UTF_8);
  }

  /// The byte a short escape stands for.
  private static byte unescaped(byte escape) {
    return switch (escape) {
      case 'b' -> '\b';
      case 't' -> '\t';
      case 'n' -> '\n';
      case 'f' -> '\f';
      case 'r' -> '\r';
      default -> escape;
    };
  }

  /// Reads `true`, `false` or `null`.
  private Token literal(String word, Token token) throws NotCanonical {
    if (word.length() > end - at) throw refusal("not a value");
    for (int i = 0; i < word.length(); i++) {
      if (bytes[at + i] != word.charAt(i)) {
        throw refusal("not a value");
      }
    }
    at += word.length();
    return scalar(token);
  }

  /// Reads an integer as the canonical form writes it: `0`, or an optional `-` and a digit 1 to 9
  /// and any more digits, within the signed 64-bit range.
  private long integerValue() throws NotCanonical {
    boolean negative = accept('-');
    int first = at;
    if (!atDigit()) {
      throw refusal("not a value");
    }
    if (bytes[at] == '0') {
      at++;
      if (negative) {
        throw refusal("-0 is not how the canonical bytes write zero");
      }
      return 0;
    }
    // The magnitude is accumulated negatively, as Long.parseLong does, because the range of a
    // negative is one larger.
    long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
    long result = 0;
    while (atDigit()) {
      int digit = bytes[at++] - '0';
      boolean overflow = result < limit / DECIMAL || result * DECIMAL < limit + digit;
      if (overflow) {
        throw new NotCanonical(
            "the integer at byte " + first + " is outside the signed 64-bit range");
      }
      result = result * DECIMAL - digit;
    }
    return negative ? result : -result;
  }

  private boolean atDigit() {
    return at < end && bytes[at] >= '0' && bytes[at] <= '9';
  }

  /// Moves past the byte when it is next, and says whether it was.
  private boolean accept(char c) {
    if (at < end && bytes[at] == c) {
      at++;
      return true;
    }
    return false;
  }

  private void expect(char c) throws NotCanonical {
    if (!accept(c)) {
      throw refusal("'" + c + "' is missing");
    }
  }

  private NotCanonical refusal(String reason) {
    return new NotCanonical(reason + " at byte " + at);
  }
}
