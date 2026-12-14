package org.assemblyengine.build.fixtures;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.build.reference.ReferenceJson;

/// A block entity payload as a tree, for the block entity fields model: the sync protocol's payload
/// form (binary NBT in base64) read and written, and the payload text of the contract read. It
/// shares no code with the sync protocol's reader or with the fidelity check's, so the model is a
/// second reading of the same rules.
final class PayloadTree {
  private static final int BYTE = 1;
  private static final int SHORT = 2;
  private static final int INT = 3;
  private static final int LONG = 4;
  private static final int FLOAT = 5;
  private static final int DOUBLE = 6;
  private static final int BYTE_ARRAY = 7;
  private static final int STRING = 8;
  private static final int LIST = 9;
  private static final int COMPOUND = 10;
  private static final int INT_ARRAY = 11;
  private static final int LONG_ARRAY = 12;
  // The game refuses data nested deeper than this, so no payload it wrote is deeper.
  private static final int READ_DEPTH = 512;
  private static final int TEXT_DEPTH = 32;
  private static final int LONGEST_STRING = 65_535;

  /// The quota a client reads the update tag of a block entity under. The game's reader charges
  /// each tag it reads against it by its own accounting, which is not the length of the text or of
  /// the bytes: a small tag is charged many times its size.
  static final long QUOTA = 2_097_152L;

  /// What the update tag holds besides the payload (its keys and the block entity's own fields) is
  /// charged against the same quota, so a payload may use the quota less this much.
  static final long RESERVED = 65_536L;

  /// The most a planned payload may be charged.
  static final long BOUND = QUOTA - RESERVED;

  private static final Set<String> NOT_IN_A_PAYLOAD = Set.of("id", "x", "y", "z");

  private PayloadTree() {}

  /// One tag of a payload.
  sealed interface Tag permits Leaf, Listed, Compound {}

  /// A tag the model does not take apart: its type and the bytes that follow its name, one
  /// character to the byte.
  record Leaf(int type, String bytes) implements Tag {}

  /// A list tag: the type of its elements, which an empty list gives as 0, and the elements.
  record Listed(int elementType, List<Tag> elements) implements Tag {}

  /// A compound tag, whose entries ascend by name in code point order.
  record Compound(SortedMap<String, Tag> entries) implements Tag {
    Compound {
      var ordered = new TreeMap<String, Tag>(ReferenceJson::compareCodePoints);
      ordered.putAll(entries);
      entries = Collections.unmodifiableSortedMap(ordered);
    }
  }

  /// Why a payload text is not a payload text.
  enum Reason {
    SYNTAX,
    TRAILING,
    LEADING_ZERO,
    NEGATIVE_ZERO,
    NON_ASCII_DIGIT,
    CONTROL_CHARACTER,
    BAD_ESCAPE,
    DUPLICATE_KEY,
    RANGE_BYTE,
    RANGE_SHORT,
    RANGE_INT,
    RANGE_LONG,
    MIXED_LIST,
    DEPTH,
    STRING_LENGTH,
    UNPAIRED_SURROGATE
  }

  /// A payload text read: the tree it gives, or the first rule it breaks.
  record Text(Optional<Compound> tree, Optional<Reason> reason) {}

  // ---- the payload text

  /// Reads a payload text by the grammar and the limits of the contract.
  static Text read(String text) {
    // A surrogate with no partner is no code point a text can spell, and no string a payload holds
    // is made of it.
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (Character.isHighSurrogate(c)
          && i + 1 < text.length()
          && Character.isLowSurrogate(text.charAt(i + 1))) {
        i++;
      } else if (Character.isSurrogate(c)) {
        return new Text(Optional.empty(), Optional.of(Reason.UNPAIRED_SURROGATE));
      }
    }

    var reader = new TextReader(text);
    try {
      Compound root = reader.compound(1);
      if (reader.at != text.length()) {
        throw new Broken(Reason.TRAILING);
      }
      return new Text(Optional.of(root), Optional.empty());
    } catch (Broken broken) {
      return new Text(Optional.empty(), Optional.of(broken.reason));
    }
  }

  private static final class Broken extends Exception {
    private static final long serialVersionUID = 1L;
    private final Reason reason;

    Broken(Reason reason) {
      super(reason.name(), null, false, false);
      this.reason = reason;
    }
  }

  private static final class TextReader {
    private final String text;
    private int at;

    TextReader(String text) {
      this.text = text;
    }

    private char peek() throws Broken {
      if (at >= text.length()) {
        throw new Broken(Reason.SYNTAX);
      }
      return text.charAt(at);
    }

    private boolean next(char c) {
      if (at < text.length() && text.charAt(at) == c) {
        at++;
        return true;
      }
      return false;
    }

    private void expect(char c) throws Broken {
      if (!next(c)) {
        throw new Broken(Reason.SYNTAX);
      }
    }

    Compound compound(int depth) throws Broken {
      if (depth > TEXT_DEPTH) {
        throw new Broken(Reason.DEPTH);
      }
      expect('{');
      var entries = new TreeMap<String, Tag>(ReferenceJson::compareCodePoints);
      if (next('}')) {
        return new Compound(entries);
      }
      do {
        String name = string();
        expect(':');
        Tag value = value(depth);
        if (entries.put(name, value) != null) {
          throw new Broken(Reason.DUPLICATE_KEY);
        }
      } while (next(','));
      expect('}');
      return new Compound(entries);
    }

    private Tag value(int depth) throws Broken {
      char c = peek();
      if (c == '{') {
        return compound(depth + 1);
      }
      if (c == '"') {
        return stringTag(string());
      }
      if (c == '[') {
        boolean array =
            at + 2 < text.length()
                && "BIL".indexOf(text.charAt(at + 1)) >= 0
                && text.charAt(at + 2) == ';';
        return array ? array(depth + 1) : list(depth + 1);
      }
      return number(Optional.empty());
    }

    private Tag list(int depth) throws Broken {
      if (depth > TEXT_DEPTH) {
        throw new Broken(Reason.DEPTH);
      }
      expect('[');
      var elements = new ArrayList<Tag>();
      if (!next(']')) {
        do {
          elements.add(value(depth));
        } while (next(','));
        expect(']');
      }

      int type = elements.isEmpty() ? 0 : typeOf(elements.get(0));
      for (Tag element : elements) {
        if (typeOf(element) != type) {
          throw new Broken(Reason.MIXED_LIST);
        }
      }
      return new Listed(type, elements);
    }

    // [B; ...], [I; ...] or [L; ...]: the elements are numbers of the one type the letter names.
    private Tag array(int depth) throws Broken {
      if (depth > TEXT_DEPTH) {
        throw new Broken(Reason.DEPTH);
      }
      expect('[');
      char kind = text.charAt(at);
      at += 2;
      int type = kind == 'B' ? BYTE : kind == 'I' ? INT : LONG;
      var bytes = new StringBuilder();
      int count = 0;
      if (!next(']')) {
        do {
          Leaf element = number(Optional.of(type));
          bytes.append(element.bytes());
          count++;
        } while (next(','));
        expect(']');
      }

      int arrayType = kind == 'B' ? BYTE_ARRAY : kind == 'I' ? INT_ARRAY : LONG_ARRAY;
      return new Leaf(
          arrayType,
          latin(
                  new byte[] {
                    (byte) (count >>> 24), (byte) (count >>> 16), (byte) (count >>> 8), (byte) count
                  })
              + bytes);
    }

    // An integer and its suffix. Inside an array the type is fixed, and a number of another type
    // is not in the grammar.
    private Leaf number(Optional<Integer> fixed) throws Broken {
      BigInteger value = integer();
      int type = integerType();
      if (fixed.isPresent() && fixed.get() != type) {
        throw new Broken(Reason.SYNTAX);
      }
      return leaf(type, value);
    }

    private BigInteger integer() throws Broken {
      int start = at;
      boolean negative = next('-');
      char first = peek();
      if (first == '0') {
        at++;
        if (negative) {
          throw new Broken(Reason.NEGATIVE_ZERO);
        }
        if (at < text.length() && isAsciiDigit(text.charAt(at))) {
          throw new Broken(Reason.LEADING_ZERO);
        }
      } else if (isAsciiDigit(first)) {
        while (at < text.length() && isAsciiDigit(text.charAt(at))) {
          at++;
        }
      } else if (Character.isDigit(first)) {
        throw new Broken(Reason.NON_ASCII_DIGIT);
      } else {
        throw new Broken(Reason.SYNTAX);
      }

      if (at < text.length()
          && Character.isDigit(text.charAt(at))
          && !isAsciiDigit(text.charAt(at))) {
        throw new Broken(Reason.NON_ASCII_DIGIT);
      }

      return new BigInteger(text.substring(start, at));
    }

    private int integerType() {
      if (next('b')) {
        return BYTE;
      }
      if (next('s')) {
        return SHORT;
      }
      return next('L') ? LONG : INT;
    }

    private static Leaf leaf(int type, BigInteger value) throws Broken {
      int width =
          switch (type) {
            case BYTE -> 1;
            case SHORT -> 2;
            case INT -> 4;
            default -> 8;
          };
      BigInteger limit = BigInteger.ONE.shiftLeft(width * 8 - 1);
      if (value.compareTo(limit.negate()) < 0 || value.compareTo(limit) >= 0) {
        throw new Broken(
            switch (type) {
              case BYTE -> Reason.RANGE_BYTE;
              case SHORT -> Reason.RANGE_SHORT;
              case INT -> Reason.RANGE_INT;
              default -> Reason.RANGE_LONG;
            });
      }

      long number = value.longValueExact();
      var bytes = new byte[width];
      for (int i = 0; i < width; i++) {
        bytes[i] = (byte) (number >>> (8 * (width - 1 - i)));
      }
      return new Leaf(type, latin(bytes));
    }

    private static boolean isAsciiDigit(char c) {
      return c >= '0' && c <= '9';
    }

    // A string between double quotes, with \" and \\ as its escapes and no control character.
    private String string() throws Broken {
      expect('"');
      var chars = new StringBuilder();
      while (true) {
        char c = peek();
        at++;
        if (c == '"') {
          break;
        }
        if (c < 0x20) {
          throw new Broken(Reason.CONTROL_CHARACTER);
        }
        if (c == '\\') {
          char escaped = peek();
          at++;
          if (escaped != '"' && escaped != '\\') {
            throw new Broken(Reason.BAD_ESCAPE);
          }
          chars.append(escaped);
        } else {
          chars.append(c);
        }
      }

      if (modifiedLength(chars) > LONGEST_STRING) {
        throw new Broken(Reason.STRING_LENGTH);
      }
      return chars.toString();
    }

    private static Tag stringTag(String value) {
      return new Leaf(STRING, latin(modified(value)));
    }
  }

  private static int modifiedLength(CharSequence chars) {
    int length = 0;
    for (int i = 0; i < chars.length(); i++) {
      char c = chars.charAt(i);
      length += c >= 1 && c <= 0x7f ? 1 : c <= 0x7ff ? 2 : 3;
    }
    return length;
  }

  // A string as the length of two bytes and modified UTF-8, which is what DataOutput writes.
  private static byte[] modified(String value) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeUTF(value);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return bytes.toByteArray();
  }

  private static String latin(byte[] bytes) {
    return new String(bytes, StandardCharsets.ISO_8859_1);
  }

  /// The NBT type of a tag.
  static int typeOf(Tag tag) {
    return switch (tag) {
      case Leaf leaf -> leaf.type();
      case Listed _ -> LIST;
      case Compound _ -> COMPOUND;
    };
  }

  /// What the game's reader charges against the quota for a payload whose root is this compound:
  /// every tag has a charge of its own, and a list, an array, a string and a compound's name add to
  /// it by their length.
  static long accounted(Compound root) {
    return charge(root);
  }

  private static long charge(Tag tag) {
    return switch (tag) {
      case Leaf leaf -> chargeLeaf(leaf);
      case Listed listed ->
          37
              + 4L * listed.elements().size()
              + listed.elements().stream().mapToLong(PayloadTree::charge).sum();
      // The name is charged as it is read and the entry again as it is added to the compound.
      case Compound compound ->
          48
              + compound.entries().entrySet().stream()
                  .mapToLong(
                      entry -> 28 + 2L * entry.getKey().length() + 36 + charge(entry.getValue()))
                  .sum();
    };
  }

  private static long chargeLeaf(Leaf leaf) {
    return switch (leaf.type()) {
      case BYTE -> 9;
      case SHORT -> 10;
      case INT, FLOAT -> 12;
      case LONG, DOUBLE -> 16;
      // The bytes of an array are its four of length and then its elements, which the game charges
      // for by their width: so the bytes after the length are the charge.
      case BYTE_ARRAY, INT_ARRAY, LONG_ARRAY -> 24 + leaf.bytes().length() - 4;
      case STRING -> 36 + 2L * characters(leaf.bytes());
      default -> throw new IllegalStateException("no such tag type " + leaf.type());
    };
  }

  // The characters of a string tag: its bytes, after the two of length, that are not a continuation
  // of
  // a character in modified UTF-8.
  private static long characters(String bytes) {
    return bytes.substring(2).chars().filter(b -> (b & 0xC0) != 0x80).count();
  }

  // ---- the payload form of the sync protocol

  /// Reads a payload in the form of the sync protocol, or nothing when it is not one.
  static Optional<Compound> decode(String payload) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(payload);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }

    try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
      if (in.readUnsignedByte() != COMPOUND || !in.readUTF().isEmpty()) {
        return Optional.empty();
      }

      Compound root = compound(in, 1);
      boolean clean = Collections.disjoint(root.entries().keySet(), NOT_IN_A_PAYLOAD);
      return clean && in.available() == 0 ? Optional.of(root) : Optional.empty();
    } catch (IOException e) {
      // A cut payload, names that do not ascend, a type that is no tag, or a depth the game
      // refuses.
      return Optional.empty();
    }
  }

  private static Compound compound(DataInputStream in, int depth) throws IOException {
    var entries = new TreeMap<String, Tag>(ReferenceJson::compareCodePoints);
    while (true) {
      int type = in.readUnsignedByte();
      if (type == 0) {
        return new Compound(entries);
      }

      String name = in.readUTF();
      if (!entries.isEmpty() && ReferenceJson.compareCodePoints(entries.lastKey(), name) >= 0) {
        throw new IOException("names must ascend");
      }
      entries.put(name, tag(type, in, depth));
    }
  }

  private static Tag tag(int type, DataInputStream in, int depth) throws IOException {
    if (depth > READ_DEPTH) {
      throw new IOException("nested too deep");
    }

    return switch (type) {
      case BYTE -> leaf(type, in, 1);
      case SHORT -> leaf(type, in, 2);
      case INT, 5 -> leaf(type, in, 4);
      case LONG, 6 -> leaf(type, in, 8);
      case BYTE_ARRAY -> array(type, in, 1);
      case STRING -> string(in);
      case LIST -> list(in, depth);
      case COMPOUND -> compound(in, depth + 1);
      case INT_ARRAY -> array(type, in, 4);
      case LONG_ARRAY -> array(type, in, 8);
      default -> throw new IOException("no such tag type");
    };
  }

  private static Leaf leaf(int type, DataInputStream in, int width) throws IOException {
    return new Leaf(type, latin(take(in, width)));
  }

  private static Leaf array(int type, DataInputStream in, int width) throws IOException {
    int count = in.readInt();
    if (count < 0 || (long) count * width > in.available()) {
      throw new IOException("array longer than the payload");
    }
    byte[] header = {
      (byte) (count >>> 24), (byte) (count >>> 16), (byte) (count >>> 8), (byte) count
    };
    return new Leaf(type, latin(header) + latin(take(in, count * width)));
  }

  private static Leaf string(DataInputStream in) throws IOException {
    byte[] length = take(in, 2);
    int size = ((length[0] & 0xff) << 8) | (length[1] & 0xff);
    return new Leaf(STRING, latin(length) + latin(take(in, size)));
  }

  private static Listed list(DataInputStream in, int depth) throws IOException {
    int type = in.readUnsignedByte();
    int count = in.readInt();
    if (count <= 0) {
      return new Listed(type, List.of());
    }
    if (type == 0 || count > in.available()) {
      throw new IOException("list longer than the payload");
    }

    var elements = new ArrayList<Tag>();
    for (int i = 0; i < count; i++) {
      elements.add(tag(type, in, depth + 1));
    }
    return new Listed(type, elements);
  }

  private static byte[] take(DataInputStream in, int count) throws IOException {
    byte[] bytes = in.readNBytes(count);
    if (bytes.length < count) {
      throw new IOException("payload ends inside a tag");
    }
    return bytes;
  }

  /// Writes a payload in the form of the sync protocol: the entries of every compound in ascending
  /// code point order of their names, an empty root name, and base64 with padding.
  static String encode(Compound root) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeByte(COMPOUND);
      out.writeUTF("");
      write(root, out);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return Base64.getEncoder().encodeToString(bytes.toByteArray());
  }

  private static void write(Compound compound, DataOutputStream out) throws IOException {
    for (var entry : compound.entries().entrySet()) {
      out.writeByte(typeOf(entry.getValue()));
      out.writeUTF(entry.getKey());
      writeValue(entry.getValue(), out);
    }
    out.writeByte(0);
  }

  private static void writeValue(Tag tag, DataOutputStream out) throws IOException {
    switch (tag) {
      case Leaf leaf -> out.write(leaf.bytes().getBytes(StandardCharsets.ISO_8859_1));
      case Listed listed -> {
        out.writeByte(listed.elementType());
        out.writeInt(listed.elements().size());
        for (Tag element : listed.elements()) {
          writeValue(element, out);
        }
      }
      case Compound compound -> write(compound, out);
    }
  }

  // ---- paths

  /// The tag at a path, through compounds only.
  static Optional<Tag> find(Compound root, List<String> path) {
    Tag at = root;
    for (String name : path) {
      if (!(at instanceof Compound compound) || !compound.entries().containsKey(name)) {
        return Optional.empty();
      }
      at = compound.entries().get(name);
    }
    return Optional.of(at);
  }

  /// A copy of the payload without the tag at each path; a path that is not there leaves it be.
  static Compound without(Compound root, List<List<String>> paths) {
    Compound kept = root;
    for (List<String> path : paths) {
      kept = remove(kept, path, 0);
    }
    return kept;
  }

  private static Compound remove(Compound compound, List<String> path, int at) {
    String name = path.get(at);
    Tag tag = compound.entries().get(name);
    if (tag == null) {
      return compound;
    }

    var entries = new TreeMap<>(compound.entries());
    if (at == path.size() - 1) {
      entries.remove(name);
    } else if (tag instanceof Compound inner) {
      entries.put(name, remove(inner, path, at + 1));
    }
    return new Compound(entries);
  }

  /// A copy of the payload with the tag at each path taken from `current`, or removed when
  /// `current` holds none there.
  static Compound carried(Compound write, Compound current, List<List<String>> paths) {
    Compound result = write;
    for (List<String> path : paths) {
      Optional<Tag> held = find(current, path);
      result = held.isPresent() ? put(result, path, 0, held.get()) : remove(result, path, 0);
    }
    return result;
  }

  /// A copy of the payload with the tag at a path set to a value, making the compounds on the way.
  static Compound put(Compound compound, List<String> path, int at, Tag value) {
    var entries = new TreeMap<>(compound.entries());
    String name = path.get(at);
    if (at == path.size() - 1) {
      entries.put(name, value);
    } else {
      Tag below = entries.get(name);
      Compound child =
          below instanceof Compound existing ? existing : new Compound(new TreeMap<>());
      entries.put(name, put(child, path, at + 1, value));
    }
    return new Compound(entries);
  }
}
