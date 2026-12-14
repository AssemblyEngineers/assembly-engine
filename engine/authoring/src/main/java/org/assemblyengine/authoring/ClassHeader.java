package org.assemblyengine.authoring;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeMap;

/// What the check of a part's entry reads of a class file: its access flags, its superclass and
/// interfaces, and the access, name and descriptor of each method it declares. Reading it loads no
/// class and runs none of its code, so a part refused for its entry has run nothing.
///
/// @param access the class's access flags
/// @param superclass the binary name of its superclass, empty for `java.lang.Object` itself
/// @param interfaces the binary names of the interfaces it names directly
/// @param methods the methods it declares
record ClassHeader(
    int access, Optional<String> superclass, List<String> interfaces, List<Method> methods) {
  static final int PUBLIC = 0x0001;
  static final int INTERFACE = 0x0200;
  static final int ABSTRACT = 0x0400;

  private static final int MAGIC = 0xCAFEBABE;

  /// A method a class declares.
  ///
  /// @param access its access flags
  /// @param name its name, `<init>` for a constructor
  /// @param descriptor its descriptor, `()V` for a constructor of no argument
  record Method(int access, String name, String descriptor) {}

  /// Reads the header of a class file, or nothing when the bytes are no class file as far as its
  /// methods.
  static Optional<ClassHeader> read(byte[] bytes) {
    try {
      return new Reader(new DataInputStream(new ByteArrayInputStream(bytes))).header();
    } catch (IOException _) {
      // Bytes that end early or hold a bad entry are no class file, which the check refuses as an
      // entry the worker cannot construct.
      return Optional.empty();
    }
  }

  /// Reads one class file from its first byte.
  private static final class Reader {
    private final DataInputStream in;
    private final TreeMap<Integer, String> utf8 = new TreeMap<>();
    private final TreeMap<Integer, Integer> classNames = new TreeMap<>();

    Reader(DataInputStream in) {
      this.in = in;
    }

    /// Reads the magic number, the constant pool, the class's names and its methods, or nothing for
    /// bytes that do not begin as a class file.
    Optional<ClassHeader> header() throws IOException {
      if (in.readInt() != MAGIC) {
        return Optional.empty();
      }
      in.readUnsignedShort();
      in.readUnsignedShort();
      int count = in.readUnsignedShort();
      for (int index = 1; index < count; index++) {
        index += entry(index);
      }

      int access = in.readUnsignedShort();
      in.readUnsignedShort();
      int superIndex = in.readUnsignedShort();
      Optional<String> superclass =
          superIndex == 0 ? Optional.empty() : Optional.of(className(superIndex));
      var interfaces = new ArrayList<String>();
      int interfaceCount = in.readUnsignedShort();
      for (int i = 0; i < interfaceCount; i++) {
        interfaces.add(className(in.readUnsignedShort()));
      }

      members();
      return Optional.of(new ClassHeader(access, superclass, interfaces, members()));
    }

    /// Reads one entry of the constant pool, and gives the count of further slots it takes: 1 for a
    /// long and a double, 0 for any other.
    private int entry(int index) throws IOException {
      int tag = in.readUnsignedByte();
      switch (tag) {
        case 1 -> utf8.put(index, in.readUTF());
        case 7 -> classNames.put(index, in.readUnsignedShort());
        case 8, 16, 19, 20 -> in.skipNBytes(2);
        case 15 -> in.skipNBytes(3);
        case 3, 4, 9, 10, 11, 12, 17, 18 -> in.skipNBytes(4);
        case 5, 6 -> {
          in.skipNBytes(8);
          return 1;
        }
        default -> throw new IOException("unknown constant pool tag " + tag);
      }
      return 0;
    }

    /// The binary name a `Class` entry names.
    private String className(int index) throws IOException {
      Integer name = classNames.get(index);
      String text = name == null ? null : utf8.get(name);
      if (text == null) {
        throw new IOException("no class name at " + index);
      }
      return text.replace('/', '.');
    }

    /// Reads a table of fields or methods.
    private List<Method> members() throws IOException {
      var members = new ArrayList<Method>();
      int count = in.readUnsignedShort();
      for (int i = 0; i < count; i++) {
        int access = in.readUnsignedShort();
        String name = text(in.readUnsignedShort());
        String descriptor = text(in.readUnsignedShort());
        int attributes = in.readUnsignedShort();
        for (int a = 0; a < attributes; a++) {
          in.readUnsignedShort();
          in.skipNBytes(Integer.toUnsignedLong(in.readInt()));
        }
        members.add(new Method(access, name, descriptor));
      }
      return members;
    }

    /// The characters of a `Utf8` entry.
    private String text(int index) throws IOException {
      String text = utf8.get(index);
      if (text == null) {
        throw new IOException("no text at " + index);
      }
      return text;
    }
  }
}
