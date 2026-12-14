package org.assemblyengine.engine.registry.isolation;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

/// A constant pool written entry by entry, and a class file that holds it, so a test can give a
/// class exactly the entries it needs, or break exactly one structural check of the reader.
final class ClassPool {
  static final int UTF8 = 1;
  static final int CLASS = 7;
  static final int FIELDREF = 9;
  static final int METHODREF = 10;
  static final int INTERFACE_METHODREF = 11;
  static final int NAME_AND_TYPE = 12;
  static final int METHOD_HANDLE = 15;
  static final int INVOKE_DYNAMIC = 18;

  private final ByteArrayOutputStream entries = new ByteArrayOutputStream();
  private final ByteArrayOutputStream methods = new ByteArrayOutputStream();
  private int count = 1;
  private int methodCount;

  /// A pool with the same entries, which later entries of either do not change.
  ClassPool copy() {
    var copy = new ClassPool();
    copy.entries.writeBytes(entries.toByteArray());
    copy.methods.writeBytes(methods.toByteArray());
    copy.count = count;
    copy.methodCount = methodCount;
    return copy;
  }

  /// Adds an entry of a tag and its bytes, and gives its index.
  int entry(int tag, byte[]... parts) {
    entries.write(tag);
    for (byte[] part : parts) {
      entries.writeBytes(part);
    }
    return count++;
  }

  /// Adds a `Long` or `Double` entry, which takes the next index too.
  void wide(int tag) {
    entry(tag, new byte[8]);
    count++;
  }

  int utf8(String ascii) {
    return utf8Bytes(ascii.getBytes(StandardCharsets.US_ASCII));
  }

  int utf8Bytes(byte[] bytes) {
    return entry(UTF8, u2(bytes.length), bytes);
  }

  int classEntry(String name) {
    return entry(CLASS, u2(utf8(name)));
  }

  /// Adds a member entry of a tag with its own `Class` and `NameAndType` entries.
  void ref(int tag, String owner, String name, String descriptor) {
    member(tag, owner, name, descriptor);
  }

  /// Adds a `MethodHandle` entry that refers to a member entry, and gives its index.
  int handle(int reference) {
    return entry(METHOD_HANDLE, new byte[] {6}, u2(reference));
  }

  /// Adds an `InvokeDynamic` entry of a descriptor with its own `NameAndType` entry.
  void callSite(String descriptor) {
    int type = entry(NAME_AND_TYPE, u2(utf8("join")), u2(utf8(descriptor)));
    entry(INVOKE_DYNAMIC, u2(0), u2(type));
  }

  /// Adds a member entry of a tag with its own `Class` and `NameAndType` entries, and gives the
  /// index of the member entry.
  int member(int tag, String owner, String name, String descriptor) {
    int type = entry(NAME_AND_TYPE, u2(utf8(name)), u2(utf8(descriptor)));
    return entry(tag, u2(classEntry(owner)), u2(type));
  }

  /// Adds a method with no attributes, whose name and descriptor are their own `Utf8` entries.
  void method(String name, String descriptor) {
    methods.writeBytes(u2(0x0001));
    methods.writeBytes(u2(utf8(name)));
    methods.writeBytes(u2(utf8(descriptor)));
    methods.writeBytes(u2(0));
    methodCount++;
  }

  /// Adds a method with a `Code` attribute of one `return`, whose exception table has a handler for
  /// each catch type, which is the index of a `Class` entry or 0 for a handler of everything.
  void methodCatching(String name, String descriptor, int... catchTypes) {
    var code = new ByteArrayOutputStream();
    // The stack and locals sizes, a code length of one, and the `return` instruction.
    code.writeBytes(u2(0));
    code.writeBytes(u2(1));
    code.writeBytes(u4(1));
    code.write(0xb1);
    code.writeBytes(u2(catchTypes.length));
    for (int type : catchTypes) {
      // The range of code covered and the handler's start, then its catch type.
      code.writeBytes(u2(0));
      code.writeBytes(u2(1));
      code.writeBytes(u2(0));
      code.writeBytes(u2(type));
    }
    // An attributes count of none.
    code.writeBytes(u2(0));

    methods.writeBytes(u2(0x0001));
    methods.writeBytes(u2(utf8(name)));
    methods.writeBytes(u2(utf8(descriptor)));
    methods.writeBytes(u2(1));
    methods.writeBytes(u2(utf8("Code")));
    methods.writeBytes(u4(code.size()));
    methods.writeBytes(code.toByteArray());
    methodCount++;
  }

  /// The class file of this pool with a `this_class` of 0, which no step checks, a superclass
  /// index, interface indexes, no field and the methods added.
  byte[] build(int superclass, int... interfaces) {
    var out = new ByteArrayOutputStream();
    out.writeBytes(throughInterfaces(superclass, interfaces));
    out.writeBytes(u2(0));
    out.writeBytes(u2(methodCount));
    out.writeBytes(methods.toByteArray());
    return out.toByteArray();
  }

  /// The class file of this pool as far as its interfaces, for a test to add fields and methods of
  /// its own bytes.
  byte[] throughInterfaces(int superclass, int... interfaces) {
    var out = new ByteArrayOutputStream();
    out.writeBytes(HexFormat.of().parseHex("cafebabe00000045"));
    out.writeBytes(u2(count));

    out.writeBytes(entries.toByteArray());

    out.writeBytes(u2(0x0011));
    out.writeBytes(u2(0));
    out.writeBytes(u2(superclass));

    out.writeBytes(u2(interfaces.length));
    for (int index : interfaces) {
      out.writeBytes(u2(index));
    }
    return out.toByteArray();
  }

  static byte[] u2(int value) {
    return new byte[] {(byte) (value >> 8), (byte) value};
  }

  static byte[] u4(int value) {
    return new byte[] {
      (byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value
    };
  }
}
