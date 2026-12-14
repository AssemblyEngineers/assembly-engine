package org.assemblyengine.sync.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;

/// A block entity payload as a tree, so [Equality] can compare two payloads with some tags removed
/// and carry the tags a mask names from one payload into another.
///
/// A payload is base64 of one uncompressed binary NBT compound with an empty root name, whose
/// compounds hold their entries in ascending code point order of their names, and whose root has no
/// `id`, `x`, `y` or `z`. Only compounds and lists are taken apart; every other tag is kept as the
/// bytes that hold it, because equality never looks inside one.
public final class Nbt {
  private static final int TAG_END = 0;
  private static final int TAG_BYTE = 1;
  private static final int TAG_SHORT = 2;
  private static final int TAG_INT = 3;
  private static final int TAG_LONG = 4;
  private static final int TAG_FLOAT = 5;
  private static final int TAG_DOUBLE = 6;
  private static final int TAG_BYTE_ARRAY = 7;
  private static final int TAG_STRING = 8;
  private static final int TAG_LIST = 9;
  private static final int TAG_COMPOUND = 10;
  private static final int TAG_INT_ARRAY = 11;
  private static final int TAG_LONG_ARRAY = 12;
  // The game refuses data nested deeper than this, so no payload it wrote is deeper.
  private static final int MAX_DEPTH = 512;
  private static final int FIRST_NAME = 0;
  private static final Set<String> NOT_IN_A_PAYLOAD = Set.of("id", "x", "y", "z");

  private Nbt() {}

  /// One tag of a payload.
  public sealed interface Tag permits Raw, Listed, Compound {}

  /// A tag equality does not take apart, as the bytes that follow its name in the encoding, held as
  /// text with one character to the byte so that two of them compare as the bytes do.
  ///
  /// @param type the tag type
  /// @param bytes the value's bytes, one character each
  public record Raw(int type, String bytes) implements Tag {}

  /// A list tag.
  ///
  /// @param elementType the type every element has
  /// @param elements the elements, in order
  public record Listed(int elementType, List<Tag> elements) implements Tag {
    /// Takes a copy of the elements.
    public Listed {
      elements = List.copyOf(elements);
    }
  }

  /// A compound tag, whose entries ascend by name in code point order.
  ///
  /// @param entries the entries by name
  public record Compound(SortedMap<String, Tag> entries) implements Tag {
    /// Takes a copy of the entries, ordered by code point.
    public Compound {
      var ordered = new TreeMap<String, Tag>(CodePointOrder.INSTANCE);
      ordered.putAll(entries);
      entries = Collections.unmodifiableSortedMap(new TreeMap<>(ordered));
    }
  }

  /// Aborts a read deep in a payload, carrying the reason. Only [#parse] catches it, and answers
  /// that the payload is no payload.
  private static final class Malformed extends IOException {
    private static final long serialVersionUID = 1L;

    Malformed(String message) {
      super(message);
    }
  }

  /// Reads a payload, or nothing when it is not base64 of a compound in the form described above.
  ///
  /// @param payload the payload, in base64
  /// @return its root compound, or nothing
  public static Optional<Compound> parse(String payload) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(payload);
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }

    try (var in = new DataInputStream(new ByteArrayInputStream(bytes))) {
      if (in.readUnsignedByte() != TAG_COMPOUND || !in.readUTF().isEmpty()) {
        return Optional.empty();
      }

      Compound root = readCompound(in, 1);
      boolean clean = Collections.disjoint(root.entries().keySet(), NOT_IN_A_PAYLOAD);
      return clean && in.available() == 0 ? Optional.of(root) : Optional.empty();
    } catch (Malformed e) {
      return Optional.empty();
    } catch (IOException e) {
      // The stream is a byte array, so the only failure is a payload that ends inside a tag.
      return Optional.empty();
    }
  }

  /// Reads the entries of a compound up to its end tag, which the names must ascend through.
  private static Compound readCompound(DataInputStream in, int depth) throws IOException {
    var entries = new TreeMap<String, Tag>(CodePointOrder.INSTANCE);
    while (true) {
      int type = in.readUnsignedByte();
      if (type == TAG_END) {
        return new Compound(entries);
      }
      String name = in.readUTF();
      if (!entries.isEmpty() && CodePointOrder.INSTANCE.compare(entries.lastKey(), name) >= 0) {
        throw new Malformed("names must ascend");
      }
      entries.put(name, readValue(type, in, depth));
    }
  }

  /// Reads the value of a tag of a type.
  private static Tag readValue(int type, DataInputStream in, int depth) throws IOException {
    if (depth > MAX_DEPTH) {
      throw new Malformed("nested too deep");
    }
    return switch (type) {
      case TAG_BYTE -> raw(type, in, Byte.BYTES);
      case TAG_SHORT -> raw(type, in, Short.BYTES);
      case TAG_INT, TAG_FLOAT -> raw(type, in, Integer.BYTES);
      case TAG_LONG, TAG_DOUBLE -> raw(type, in, Long.BYTES);
      case TAG_BYTE_ARRAY -> array(type, in, Byte.BYTES);
      case TAG_INT_ARRAY -> array(type, in, Integer.BYTES);
      case TAG_LONG_ARRAY -> array(type, in, Long.BYTES);
      case TAG_STRING -> string(in);
      case TAG_LIST -> readList(in, depth);
      case TAG_COMPOUND -> readCompound(in, depth + 1);
      default -> throw new Malformed("no such tag type");
    };
  }

  private static Raw raw(int type, DataInputStream in, int width) throws IOException {
    return new Raw(type, text(take(in, width)));
  }

  /// An array tag: a count, then that many elements of a width.
  private static Raw array(int type, DataInputStream in, int width) throws IOException {
    int count = in.readInt();
    if (count < 0 || (long) count * width > in.available()) {
      throw new Malformed("array longer than the payload");
    }
    byte[] header = ByteBuffer.allocate(Integer.BYTES).putInt(count).array();
    return new Raw(type, text(header) + text(take(in, count * width)));
  }

  private static Raw string(DataInputStream in) throws IOException {
    int length = in.readUnsignedShort();
    byte[] header = ByteBuffer.allocate(Short.BYTES).putShort((short) length).array();
    return new Raw(TAG_STRING, text(header) + text(take(in, length)));
  }

  /// Reads a list: the type of its elements, their count, then the elements.
  private static Listed readList(DataInputStream in, int depth) throws IOException {
    int elementType = in.readUnsignedByte();
    int count = in.readInt();
    if (count <= 0) {
      return new Listed(elementType, List.of());
    }
    // Every element takes at least a byte, so a longer list than the rest of the payload is cut.
    if (elementType == TAG_END || count > in.available()) {
      throw new Malformed("list longer than the payload");
    }
    var elements = new ArrayList<Tag>();
    for (int i = 0; i < count; i++) {
      elements.add(readValue(elementType, in, depth + 1));
    }
    return new Listed(elementType, elements);
  }

  /// Reads exactly the given count of bytes, or fails when the payload ends first.
  private static byte[] take(DataInputStream in, int count) throws IOException {
    byte[] bytes = in.readNBytes(count);
    if (bytes.length < count) {
      throw new Malformed("payload ends inside a tag");
    }
    return bytes;
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.ISO_8859_1);
  }

  /// Writes a payload in the form described above.
  ///
  /// @param root the root compound
  /// @return the payload, in base64
  public static String encode(Compound root) {
    var bytes = new ByteArrayOutputStream();
    try (var out = new DataOutputStream(bytes)) {
      out.writeByte(TAG_COMPOUND);
      out.writeUTF("");
      writeCompound(root, out);
    } catch (IOException e) {
      // A byte array stream does not fail, so this is a broken invariant.
      throw new UncheckedIOException(e);
    }
    return Base64.getEncoder().encodeToString(bytes.toByteArray());
  }

  /// Writes the entries of a compound in ascending order of their names, then the end tag.
  private static void writeCompound(Compound compound, DataOutputStream out) throws IOException {
    for (var entry : compound.entries().entrySet()) {
      out.writeByte(typeOf(entry.getValue()));
      out.writeUTF(entry.getKey());
      writeValue(entry.getValue(), out);
    }
    out.writeByte(TAG_END);
  }

  /// Writes the value of a tag. This module compiles at Java 17, which has no pattern matching for
  /// switch, so the three kinds of tag are taken apart with instanceof.
  private static void writeValue(Tag tag, DataOutputStream out) throws IOException {
    if (tag instanceof Raw raw) {
      out.write(raw.bytes().getBytes(StandardCharsets.ISO_8859_1));
    } else if (tag instanceof Listed listed) {
      out.writeByte(listed.elementType());
      out.writeInt(listed.elements().size());
      for (Tag element : listed.elements()) {
        writeValue(element, out);
      }
    } else {
      writeCompound((Compound) tag, out);
    }
  }

  /// The type a tag is written under.
  private static int typeOf(Tag tag) {
    if (tag instanceof Raw raw) {
      return raw.type();
    }
    return tag instanceof Listed ? TAG_LIST : TAG_COMPOUND;
  }

  /// The tag at a path of names from the root, through compounds only.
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

  /// A copy of the payload without the tag at each path, which a path that is not there leaves be.
  static Compound without(Compound root, List<List<String>> paths) {
    Compound kept = root;
    for (List<String> path : paths) {
      kept = remove(kept, path, FIRST_NAME);
    }
    return kept;
  }

  /// A copy of the compound without the tag at the path from the name at `at` on.
  private static Compound remove(Compound compound, List<String> path, int at) {
    String name = path.get(at);
    if (!compound.entries().containsKey(name)) {
      return compound;
    }

    var entries = new TreeMap<>(compound.entries());
    if (at == path.size() - 1) {
      entries.remove(name);
    } else if (entries.get(name) instanceof Compound child) {
      entries.put(name, remove(child, path, at + 1));
    }
    return new Compound(entries);
  }

  /// A copy of the payload with the tag at each path taken from `current`, or removed when
  /// `current` has none there. A compound on the way that is not one in the copy is replaced.
  static Compound carried(Compound write, Compound current, List<List<String>> paths) {
    Compound result = write;
    for (List<String> path : paths) {
      Optional<Tag> held = find(current, path);
      result =
          held.isPresent()
              ? put(result, path, FIRST_NAME, held.get())
              : remove(result, path, FIRST_NAME);
    }
    return result;
  }

  /// A copy of the compound with the tag at the path from the name at `at` on set to the value.
  private static Compound put(Compound compound, List<String> path, int at, Tag value) {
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
