package org.assemblyengine.build.reference;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// A reader and writer of canonical JSON and fingerprints, written straight from the canonical JSON
/// contract for the build's gates: the canonical JSON fixture check, and the finding-catalog check,
/// which reads the catalog and its schema with `parse`, and the renders fixture check, which reads
/// the asset archive's files with `parseAny`. It shares no code with the modules that implement the
/// contract, so a fixture it accepts was not accepted by the code under test.
public final class ReferenceJson {
  private static final int MAX_DEPTH = 512;

  /// The least integer a value may hold, the least signed 64-bit integer.
  static final BigInteger MIN = BigInteger.valueOf(Long.MIN_VALUE);

  /// The greatest integer a value may hold, the greatest signed 64-bit integer.
  static final BigInteger MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private static final Pattern INTEGER = Pattern.compile("-?(0|[1-9][0-9]*)");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final HexFormat HEX = HexFormat.of();

  private ReferenceJson() {}

  /// The stage at which a byte string is refused, named as the fixtures name it.
  public enum Stage {
    UTF_8("utf-8"),
    JSON("json"),
    VALUE("value"),
    CANONICAL("canonical");

    private final String label;

    Stage(String label) {
      this.label = label;
    }

    /// The name the fixture index uses.
    public String label() {
      return label;
    }
  }

  /// Bytes refused at a stage, with the reason and the line of the problem.
  public static final class Refused extends Exception {
    private static final long serialVersionUID = 1L;

    private final Stage stage;
    private final int line;

    Refused(Stage stage, int line, String reason) {
      super(stage.label() + ": " + reason);
      this.stage = stage;
      this.line = line;
    }

    /// The stage that refused the bytes.
    public Stage stage() {
      return stage;
    }

    /// The line of the problem, counting from 1 and counting a line feed byte as a line's end.
    public int line() {
      return line;
    }
  }

  /// A JSON text as parsed, before the value rules: numbers keep their lexeme and strings may hold
  /// lone surrogates.
  public sealed interface Json {
    /// The line the value starts on, counting from 1.
    int line();
  }

  /// `true`, `false` or `null`.
  public record Literal(String word, int line) implements Json {}

  /// A number as written.
  public record Numeral(String lexeme, int line) implements Json {}

  /// A string, as UTF-16.
  public record Text(String chars, int line) implements Json {}

  /// An array.
  public record JsonArray(List<Json> elements, int line) implements Json {}

  /// An object's members in the order written.
  public record JsonObject(List<Member> members, int line) implements Json {}

  /// One member of an object.
  public record Member(String key, Json value) {}

  /// Reads bytes as canonical JSON, refusing anything but the canonical bytes of a value.
  public static Json read(byte[] bytes) throws Refused {
    Json value = parse(bytes);

    if (!Arrays.equals(write(value), bytes)) {
      // Canonical bytes hold no line feed, so the first byte that differs is on the first line.
      throw new Refused(Stage.CANONICAL, 1, "the bytes are not the canonical bytes of their value");
    }

    return value;
  }

  /// Reads bytes as a JSON text of a value in any layout: the first three stages of reading.
  public static Json parse(byte[] bytes) throws Refused {
    Json json = text(bytes);
    requireValue(json);
    return json;
  }

  /// Reads bytes as a JSON text (RFC 8259) of a value nested no deeper than 512, as the renders
  /// contract reads a file of an asset archive: no other value rule applies, so a fraction, an
  /// exponent, a lone surrogate escape and a key written twice are all kept.
  public static Json parseAny(byte[] bytes) throws Refused {
    return text(bytes);
  }

  // Decodes UTF-8 and parses the JSON text. The parser refuses nesting past the limit as it reads,
  // so no later walk of the tree is deeper than the limit.
  private static Json text(byte[] bytes) throws Refused {
    CharsetDecoder decoder =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
    ByteBuffer in = ByteBuffer.wrap(bytes);
    // UTF-8 never decodes to more UTF-16 units than it has bytes.
    CharBuffer out = CharBuffer.allocate(bytes.length);

    CoderResult result = decoder.decode(in, out, true);
    if (!result.isError()) {
      result = decoder.flush(out);
    }

    if (result.isError()) {
      try {
        result.throwException();
      } catch (CharacterCodingException e) {
        throw new Refused(
            Stage.UTF_8,
            lineAt(bytes, in.position()),
            "not well-formed UTF-8 (" + e.getMessage() + ")");
      }
    }

    return new Parser(out.flip().toString()).document();
  }

  // The line of the byte at an offset: one more than the line feeds before it.
  private static int lineAt(byte[] bytes, int offset) {
    int line = 1;
    for (int i = 0; i < offset; i++) {
      if (bytes[i] == '\n') {
        line++;
      }
    }
    return line;
  }

  /// The canonical bytes of a value that `parse` returned.
  public static byte[] write(Json value) {
    var out = new StringBuilder();
    write(value, out);
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  /// The fingerprint of a byte string.
  public static String fingerprint(byte[] bytes) {
    try {
      return "sha256:" + HEX.formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform provides SHA-256", e);
    }
  }

  /// Whether bytes are a fingerprint a reader accepts.
  public static boolean isFingerprint(byte[] bytes) {
    // ISO 8859-1 maps each byte to one char, so a byte outside ASCII can never match.
    return FINGERPRINT.matcher(new String(bytes, StandardCharsets.ISO_8859_1)).matches();
  }

  /// Ascending code point order, the key order of the contract.
  public static int compareCodePoints(String a, String b) {
    return Arrays.compare(a.codePoints().toArray(), b.codePoints().toArray());
  }

  // Applies the contract's value rules other than the depth, which the parser checks.
  private static void requireValue(Json json) throws Refused {
    switch (json) {
      case Literal _ -> {}
      case Numeral number -> {
        if (!INTEGER.matcher(number.lexeme()).matches()) {
          throw new Refused(Stage.VALUE, number.line(), number.lexeme() + " is not an integer");
        }

        var integer = new BigInteger(number.lexeme());
        if (integer.compareTo(MIN) < 0 || integer.compareTo(MAX) > 0) {
          throw new Refused(
              Stage.VALUE, number.line(), number.lexeme() + " is outside the signed 64-bit range");
        }
      }
      case Text text -> requireNoSurrogates(text.chars(), text.line());
      case JsonArray array -> {
        for (Json element : array.elements()) {
          requireValue(element);
        }
      }
      case JsonObject object -> {
        var keys = new TreeSet<String>();
        for (Member member : object.members()) {
          // A key is refused at the line of its value.
          requireNoSurrogates(member.key(), member.value().line());
          // Without lone surrogates, equal UTF-16 means equal code points.
          if (!keys.add(member.key())) {
            throw new Refused(
                Stage.VALUE,
                member.value().line(),
                "the key \"" + member.key() + "\" appears twice");
          }

          requireValue(member.value());
        }
      }
    }
  }

  private static void requireNoSurrogates(String chars, int line) throws Refused {
    for (int i = 0; i < chars.length(); i++) {
      char c = chars.charAt(i);
      if (Character.isHighSurrogate(c)
          && i + 1 < chars.length()
          && Character.isLowSurrogate(chars.charAt(i + 1))) {
        i++;
      } else if (Character.isSurrogate(c)) {
        throw new Refused(
            Stage.VALUE, line, "a string holds the lone surrogate U+" + HEX.toHexDigits(c));
      }
    }
  }

  private static void write(Json json, StringBuilder out) {
    switch (json) {
      case Literal literal -> out.append(literal.word());
      case Numeral number -> out.append(new BigInteger(number.lexeme()).toString());
      case Text text -> writeString(text.chars(), out);
      case JsonArray array -> {
        out.append('[');
        for (int i = 0; i < array.elements().size(); i++) {
          out.append(i == 0 ? "" : ",");
          write(array.elements().get(i), out);
        }
        out.append(']');
      }
      case JsonObject object -> {
        List<Member> members =
            object.members().stream()
                .sorted(Comparator.comparing(Member::key, ReferenceJson::compareCodePoints))
                .toList();

        out.append('{');
        for (int i = 0; i < members.size(); i++) {
          out.append(i == 0 ? "" : ",");
          writeString(members.get(i).key(), out);
          out.append(':');
          write(members.get(i).value(), out);
        }
        out.append('}');
      }
    }
  }

  // The contract's escape table; every other code point is written as itself.
  private static void writeString(String chars, StringBuilder out) {
    out.append('"');
    chars
        .codePoints()
        .forEach(c -> {
          switch (c) {
            case '"' -> out.append("\\\"");
            case '\\' -> out.append("\\\\");
            case '\b' -> out.append("\\b");
            case '\t' -> out.append("\\t");
            case '\n' -> out.append("\\n");
            case '\f' -> out.append("\\f");
            case '\r' -> out.append("\\r");
            default -> {
              if (c < 0x20) {
                out.append("\\u00").append(HEX.toHexDigits((byte) c));
              } else {
                out.appendCodePoint(c);
              }
            }
          }
        });
    out.append('"');
  }

  /// A parser for JSON texts as RFC 8259 defines them, refusing at the `json` stage, and at the
  /// `value` stage a text that is a JSON text but nests deeper than the limit.
  private static final class Parser {
    private final String text;
    private int at;
    // A line feed outside a string is whitespace and one inside a string is refused, so counting
    // those that whitespace skips gives the line of every place the parser reaches.
    private int line = 1;
    // The arrays and objects open at the parser's position. A value nested past the limit is
    // refused where it opens, before the parser recurses into it, so a deep text cannot overflow
    // the
    // stack.
    private int depth;

    Parser(String text) {
      this.text = text;
    }

    Json document() throws Refused {
      skipWhitespace();
      Json value = value();

      skipWhitespace();
      if (at != text.length()) {
        throw refused("text follows the value at offset " + at);
      }

      return value;
    }

    private Json value() throws Refused {
      if (at >= text.length()) {
        throw refused("a value is missing at the end");
      }

      char c = text.charAt(at);
      return c == '{' || c == '[' ? container() : scalar();
    }

    private Json scalar() throws Refused {
      return switch (text.charAt(at)) {
        case '"' -> new Text(string(), line);
        case 't' -> literal("true");
        case 'f' -> literal("false");
        case 'n' -> literal("null");
        default -> number();
      };
    }

    // A value is nested deeper than the limit exactly when a container opens at a level past it,
    // and the refusal is at that opening.
    private Json container() throws Refused {
      if (++depth > MAX_DEPTH) {
        int opening = line;
        // The stages are met in order, so a text that is too deep and also not a JSON text is
        // refused as the latter.
        requireJsonText();
        throw new Refused(Stage.VALUE, opening, "nested deeper than " + MAX_DEPTH);
      }

      Json container = text.charAt(at) == '{' ? object() : array();
      depth--;
      return container;
    }

    private Json object() throws Refused {
      int start = line;
      at++;
      var members = new ArrayList<Member>();
      skipWhitespace();
      if (accept('}')) {
        return new JsonObject(List.copyOf(members), start);
      }

      do {
        String key = key();
        members.add(new Member(key, value()));
        skipWhitespace();
      } while (accept(','));
      expect('}');
      return new JsonObject(List.copyOf(members), start);
    }

    // A member's name and the colon after it, leaving the parser at the member's value.
    private String key() throws Refused {
      skipWhitespace();
      if (at >= text.length() || text.charAt(at) != '"') {
        throw refused("a key is missing at offset " + at);
      }

      String key = string();
      skipWhitespace();
      expect(':');
      skipWhitespace();
      return key;
    }

    // Reads the whole text again, refusing at the `json` stage unless it is a JSON text. It keeps
    // the
    // open containers in a buffer rather than on the stack, so the nesting it can read is not
    // bounded.
    private void requireJsonText() throws Refused {
      at = 0;
      line = 1;
      var open = new StringBuilder();
      skipWhitespace();

      while (true) {
        if (at >= text.length()) {
          throw refused("a value is missing at the end");
        }

        char c = text.charAt(at);
        if (c == '{' || c == '[') {
          at++;
          skipWhitespace();
          if (!accept(c == '{' ? '}' : ']')) {
            open.append(c);
            if (c == '{') {
              key();
            }
            continue;
          }
        } else {
          scalar();
        }
        // A value is complete: close the containers that end here, or read the next member.
        while (true) {
          skipWhitespace();
          if (open.isEmpty()) {
            if (at != text.length()) {
              throw refused("text follows the value at offset " + at);
            }

            return;
          }

          char top = open.charAt(open.length() - 1);
          if (accept(',')) {
            if (top == '{') {
              key();
            } else {
              skipWhitespace();
            }
            break;
          }

          expect(top == '{' ? '}' : ']');
          open.setLength(open.length() - 1);
        }
      }
    }

    private Json array() throws Refused {
      int start = line;
      at++;
      var elements = new ArrayList<Json>();
      skipWhitespace();
      if (accept(']')) {
        return new JsonArray(List.copyOf(elements), start);
      }

      do {
        skipWhitespace();
        elements.add(value());
        skipWhitespace();
      } while (accept(','));
      expect(']');
      return new JsonArray(List.copyOf(elements), start);
    }

    private String string() throws Refused {
      at++;
      var chars = new StringBuilder();
      while (true) {
        if (at >= text.length()) {
          throw refused("a string is not closed");
        }

        char c = text.charAt(at++);
        if (c == '"') {
          return chars.toString();
        }
        if (c < 0x20) {
          throw refused("a string holds the raw control character U+" + HEX.toHexDigits(c));
        }
        if (c != '\\') {
          chars.append(c);
          continue;
        }

        if (at >= text.length()) {
          throw refused("an escape is cut off");
        }

        char escape = text.charAt(at++);
        switch (escape) {
          case '"', '\\', '/' -> chars.append(escape);
          case 'b' -> chars.append('\b');
          case 'f' -> chars.append('\f');
          case 'n' -> chars.append('\n');
          case 'r' -> chars.append('\r');
          case 't' -> chars.append('\t');
          case 'u' -> chars.append(unicodeEscape());
          default -> throw refused("\\" + escape + " is not an escape");
        }
      }
    }

    private char unicodeEscape() throws Refused {
      if (at + 4 > text.length()
          || !text.substring(at, at + 4)
              .chars()
              .allMatch(c -> Character.digit(c, 16) >= 0 && c < 0x80)) {
        throw refused("\\u needs four hexadecimal digits at offset " + at);
      }

      char c = (char) Integer.parseInt(text.substring(at, at + 4), 16);
      at += 4;
      return c;
    }

    private Json literal(String word) throws Refused {
      if (!text.startsWith(word, at)) {
        throw refused("not a value at offset " + at);
      }

      at += word.length();
      return new Literal(word, line);
    }

    private Json number() throws Refused {
      int start = at;
      accept('-');
      if (!accept('0')) {
        if (at >= text.length() || text.charAt(at) < '1' || text.charAt(at) > '9') {
          throw refused("not a value at offset " + start);
        }

        digits();
      }

      if (accept('.')) {
        requireDigits();
      }

      if (accept('e') || accept('E')) {
        if (!accept('+')) {
          accept('-');
        }
        requireDigits();
      }

      return new Numeral(text.substring(start, at), line);
    }

    private void requireDigits() throws Refused {
      if (at >= text.length() || !isDigit(text.charAt(at))) {
        throw refused("a digit is missing at offset " + at);
      }

      digits();
    }

    private void digits() {
      while (at < text.length() && isDigit(text.charAt(at))) {
        at++;
      }
    }

    private static boolean isDigit(char c) {
      return c >= '0' && c <= '9';
    }

    private void skipWhitespace() {
      while (at < text.length() && " \t\n\r".indexOf(text.charAt(at)) >= 0) {
        if (text.charAt(at) == '\n') {
          line++;
        }
        at++;
      }
    }

    private boolean accept(char c) {
      if (at < text.length() && text.charAt(at) == c) {
        at++;
        return true;
      }

      return false;
    }

    private void expect(char c) throws Refused {
      if (!accept(c)) {
        throw refused("expected '" + c + "' at offset " + at);
      }
    }

    private Refused refused(String reason) {
      return new Refused(Stage.JSON, line, reason);
    }
  }
}
