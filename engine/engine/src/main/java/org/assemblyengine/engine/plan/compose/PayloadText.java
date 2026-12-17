package org.assemblyengine.engine.plan.compose;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Nbt;

/// Reads the payload text of a part, a compound written as `{"name":value}` with byte, short, int
/// and long numbers, strings, lists, compounds and the three kinds of numeric array, into the tree
/// the sync protocol holds a payload as. The text has no floating point, no white space outside a
/// string and no number with a leading zero or a sign but `-`.
final class PayloadText {
  // The NBT tag types the text can give.
  static final int BYTE = 1;
  static final int SHORT = 2;
  static final int INT = 3;
  static final int LONG = 4;
  static final int BYTE_ARRAY = 7;
  static final int STRING = 8;
  static final int LIST = 9;
  static final int COMPOUND = 10;
  static final int INT_ARRAY = 11;
  static final int LONG_ARRAY = 12;

  // The root compound is the first level of nesting.
  private static final int DEEPEST = 32;
  // The length NBT gives a string, counted in the modified UTF-8 that a payload holds it in.
  private static final int LONGEST_STRING = 65_535;
  private static final int NO_TYPE = 0;

  private final String text;
  private int at;

  private PayloadText(String text) {
    this.text = text;
  }

  /// Why a text is not a payload text. It carries no detail: the plan says only that it is not one.
  private static final class Broken extends Exception {
    private static final long serialVersionUID = 1L;

    Broken() {
      super(null, null, false, false);
    }
  }

  /// The compound a text writes, or nothing when it breaks the grammar or a limit of it: a name
  /// repeated in a compound, a number out of the range of its type, a list of several tag types,
  /// nesting deeper than 32, a string or a name longer than a payload can hold it, or a surrogate
  /// that is not one half of a pair.
  static Optional<Nbt.Compound> read(String text) {
    if (hasLoneSurrogate(text)) {
      return Optional.empty();
    }

    var reader = new PayloadText(text);
    try {
      Nbt.Compound root = reader.compound(1);
      return reader.at == text.length() ? Optional.of(root) : Optional.empty();
    } catch (Broken _) {
      return Optional.empty();
    }
  }

  /// The NBT type of a tag.
  static int typeOf(Nbt.Tag tag) {
    return switch (tag) {
      case Nbt.Raw raw -> raw.type();
      case Nbt.Listed _ -> LIST;
      case Nbt.Compound _ -> COMPOUND;
    };
  }

  /// Whether a text holds a high surrogate with no low one after it, or a low one with no high one
  /// before it. Such a text has no UTF-8 and no code points to compare names by.
  private static boolean hasLoneSurrogate(String text) {
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        i++;
      } else if (Character.isSurrogate(c)) {
        return true;
      }
    }
    return false;
  }

  /// A compound at a level of nesting: entries of a name and a value, no name twice.
  private Nbt.Compound compound(int depth) throws Broken {
    nest(depth);
    expect('{');
    SortedMap<String, Nbt.Tag> entries = new TreeMap<>(CodePointOrder.INSTANCE);
    if (next('}')) {
      return new Nbt.Compound(entries);
    }

    do {
      String name = string();
      expect(':');
      if (entries.put(name, value(depth)) != null) {
        throw new Broken();
      }
    } while (next(','));
    expect('}');
    return new Nbt.Compound(entries);
  }

  /// A value inside a compound or a list at a level of nesting, told by its first character.
  private Nbt.Tag value(int depth) throws Broken {
    return switch (peek()) {
      case '{' -> compound(depth + 1);
      case '"' -> stringTag(string());
      case '[' -> arrayAhead() ? array(depth + 1) : list(depth + 1);
      default -> number(NO_TYPE);
    };
  }

  /// Whether the `[` ahead opens an array, which names its element kind and a semicolon.
  private boolean arrayAhead() {
    return at + 2 < text.length()
        && "BIL".indexOf(text.charAt(at + 1)) >= 0
        && text.charAt(at + 2) == ';';
  }

  /// A list at a level of nesting: values of one tag type, and an empty list has no type.
  private Nbt.Listed list(int depth) throws Broken {
    nest(depth);
    expect('[');
    var elements = new ArrayList<Nbt.Tag>();
    if (!next(']')) {
      do {
        elements.add(value(depth));
      } while (next(','));
      expect(']');
    }

    int type = elements.isEmpty() ? NO_TYPE : typeOf(elements.getFirst());
    for (Nbt.Tag element : elements) {
      if (typeOf(element) != type) {
        throw new Broken();
      }
    }
    return new Nbt.Listed(type, elements);
  }

  /// An array: a count, then the elements, each a number of the one type the kind names.
  private Nbt.Raw array(int depth) throws Broken {
    nest(depth);
    expect('[');
    char kind = text.charAt(at);
    at += 2;
    int element = kind == 'B' ? BYTE : kind == 'I' ? INT : LONG;
    var bytes = new ByteArrayOutputStream();
    int count = 0;
    if (!next(']')) {
      do {
        bytes.writeBytes(number(element).bytes().getBytes(StandardCharsets.ISO_8859_1));
        count++;
      } while (next(','));
      expect(']');
    }

    int type = kind == 'B' ? BYTE_ARRAY : kind == 'I' ? INT_ARRAY : LONG_ARRAY;
    byte[] header = {
      (byte) (count >>> 24), (byte) (count >>> 16), (byte) (count >>> 8), (byte) count
    };
    return new Nbt.Raw(type, latin(header) + latin(bytes.toByteArray()));
  }

  /// An integer and its suffix. Inside an array the type is fixed and a number of another type is
  /// not in the grammar.
  private Nbt.Raw number(int fixed) throws Broken {
    int start = at;
    next('-');
    digits();

    // "-0" has no spelling, and neither does a number that leads with a zero.
    String digits = text.substring(start, at);
    if (digits.equals("-0")) {
      throw new Broken();
    }

    int type = suffix();
    if (fixed != NO_TYPE && fixed != type) {
      throw new Broken();
    }
    return raw(type, new BigInteger(digits));
  }

  /// The digits of an integer: a single zero, or a first digit but zero and any digits after it.
  private void digits() throws Broken {
    char first = peek();
    if (first == '0') {
      at++;
      return;
    }

    if (first < '1' || first > '9') {
      throw new Broken();
    }
    while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
      at++;
    }
  }

  /// The type a number's suffix names, an int when it has none.
  private int suffix() {
    if (next('b')) {
      return BYTE;
    }
    if (next('s')) {
      return SHORT;
    }
    return next('L') ? LONG : INT;
  }

  /// A number as the bytes of its type, or a break when it is out of the type's range.
  private static Nbt.Raw raw(int type, BigInteger value) throws Broken {
    int width =
        switch (type) {
          case BYTE -> 1;
          case SHORT -> 2;
          case INT -> 4;
          default -> 8;
        };
    BigInteger limit = BigInteger.ONE.shiftLeft(width * 8 - 1);
    if (value.compareTo(limit.negate()) < 0 || value.compareTo(limit) >= 0) {
      throw new Broken();
    }

    long number = value.longValueExact();
    var bytes = new byte[width];
    for (int i = 0; i < width; i++) {
      bytes[i] = (byte) (number >>> (8 * (width - 1 - i)));
    }
    return new Nbt.Raw(type, latin(bytes));
  }

  /// A string between double quotes, with `\"` and `\\` as its escapes and no control character.
  private String string() throws Broken {
    expect('"');
    var chars = new StringBuilder();
    for (char c = peek(); c != '"'; c = peek()) {
      at++;
      if (c < ' ') {
        throw new Broken();
      }

      if (c == '\\') {
        char escaped = peek();
        at++;
        if (escaped != '"' && escaped != '\\') {
          throw new Broken();
        }
        chars.append(escaped);
      } else {
        chars.append(c);
      }
    }
    at++;

    if (modifiedLength(chars) > LONGEST_STRING) {
      throw new Broken();
    }
    return chars.toString();
  }

  /// The string as a tag: the two bytes of its length and its modified UTF-8, which is how a
  /// payload holds it.
  private static Nbt.Raw stringTag(String value) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeUTF(value);
    } catch (IOException e) {
      // A byte array stream does not fail, and the length was checked.
      throw new UncheckedIOException(e);
    }
    return new Nbt.Raw(STRING, latin(bytes.toByteArray()));
  }

  /// The bytes `DataOutput.writeUTF` writes for the characters, not counting the two of length.
  private static int modifiedLength(CharSequence chars) {
    int length = 0;
    for (int i = 0; i < chars.length(); i++) {
      char c = chars.charAt(i);
      length += c >= 1 && c <= 0x7f ? 1 : c <= 0x7ff ? 2 : 3;
    }
    return length;
  }

  private void nest(int depth) throws Broken {
    if (depth > DEEPEST) {
      throw new Broken();
    }
  }

  /// The character at the reading position, or a break at the end of the text.
  private char peek() throws Broken {
    if (at >= text.length()) {
      throw new Broken();
    }
    return text.charAt(at);
  }

  /// Moves past the character when it is next in the text, and says whether it was.
  private boolean next(char c) {
    if (at < text.length() && text.charAt(at) == c) {
      at++;
      return true;
    }
    return false;
  }

  private void expect(char c) throws Broken {
    if (!next(c)) {
      throw new Broken();
    }
  }

  /// The bytes as text with one character to the byte, as the sync protocol holds a tag it does not
  /// take apart.
  private static String latin(byte[] bytes) {
    return new String(bytes, StandardCharsets.ISO_8859_1);
  }
}
