package org.assemblyengine.engine.registry.isolation;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;

/// What one class a component's jar holds names, read from its class file as far as its methods and
/// the exception handlers in their code by the class file format's structural rules. Reading it
/// loads no class and runs none of its code.
///
/// @param classes the binary name of each class it names
/// @param supertypes the binary names of its superclass and superinterfaces
/// @param members each member it names
/// @param unnamed what it reaches other than by naming a class or a member
record ClassFile(
    SortedSet<String> classes,
    SortedSet<String> supertypes,
    List<Member> members,
    Unnamed unnamed) {
  /// The class a handler with no `Class` entry catches, which is every throwable.
  static final String THROWABLE = "java.lang.Throwable";

  // The repeats are possessive, since Java's matcher recurses once for each repeat of a group that
  // it may have to take back, and a name in a jar may hold thousands of parts. No part can take a
  // `/`, so the same names match.
  private static final String CLASS_NAME = "[^./;\\[]++(?:/[^./;\\[]++)*+";
  static final Pattern CLASS = Pattern.compile(CLASS_NAME);
  static final Pattern ARRAY = Pattern.compile("\\[++(?:[BCDFIJSZ]|L(" + CLASS_NAME + ");)");

  /// A field or method a class names.
  ///
  /// @param owner the binary name of the class whose member it is
  /// @param name the member's name, such as `<init>`
  /// @param descriptor its descriptor, in the form the class file format gives
  record Member(String owner, String name, String descriptor) {
    /// The member's name, a `:` and its descriptor.
    String text() {
      return name + ":" + descriptor;
    }
  }

  /// The methods of a class, read as far as the names they declare and the handlers they hold.
  private record Methods(SortedSet<String> declared, SortedSet<String> caught) {}

  /// What a class reaches other than by naming a class or a member. Each member here is written as
  /// its name, a `:` and its descriptor.
  ///
  /// @param arrayMembers each member it refers to through an array class, which resolves to a
  ///   member of `java.lang.Object` or to `clone`
  /// @param methods each method it declares
  /// @param caught the binary name of each class an exception handler of a method catches, where a
  ///   handler that catches everything catches `java.lang.Throwable`
  /// @param handles what each `MethodHandle` entry refers to, as the name of the entry's `Class`
  ///   entry, a `.` and the member
  /// @param callSites the descriptor of each `InvokeDynamic` entry
  record Unnamed(
      SortedSet<String> arrayMembers,
      SortedSet<String> methods,
      SortedSet<String> caught,
      SortedSet<String> handles,
      SortedSet<String> callSites) {}

  /// Reads a class file, or refuses bytes that are not a well-formed class file.
  static Reading<ClassFile> read(byte[] bytes) {
    try {
      return new Reading.Accepted<>(new Reader(bytes).read());
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The class an entry's name names: a class name with each `/` read as `.`, the class an array
  /// name's `L` and `;` enclose, or none for an array of a primitive type.
  private static Optional<String> named(String name) {
    if (CLASS.matcher(name).matches()) {
      return Optional.of(name.replace('/', '.'));
    }

    var array = ARRAY.matcher(name);
    if (array.matches() && array.group(1) != null) {
      return Optional.of(array.group(1).replace('/', '.'));
    }
    return Optional.empty();
  }

  private static Abort notAClass() {
    return Abort.because(Cause.NOT_A_CLASS);
  }

  /// The structural checks over one class file's bytes, read once from the first byte.
  private static final class Reader {
    private static final int MAGIC = 0xCAFEBABE;
    private static final String CODE = "Code";
    private static final int UTF8 = 1;
    private static final int INTEGER = 3;
    private static final int FLOAT = 4;
    private static final int LONG = 5;
    private static final int DOUBLE = 6;
    private static final int CLASS_ENTRY = 7;
    private static final int STRING = 8;
    private static final int FIELDREF = 9;
    private static final int METHODREF = 10;
    private static final int INTERFACE_METHODREF = 11;
    private static final int NAME_AND_TYPE = 12;
    private static final int METHOD_HANDLE = 15;
    private static final int METHOD_TYPE = 16;
    private static final int DYNAMIC = 17;
    private static final int INVOKE_DYNAMIC = 18;
    private static final int MODULE = 19;
    private static final int PACKAGE = 20;

    private final byte[] bytes;
    private int position;
    // Per constant pool index: its tag, or 0 for index 0 and the index a Long or Double takes after
    // its own; its first and second index fields; and a Utf8 entry's characters.
    private int[] tags = new int[0];
    private int[] first = new int[0];
    private int[] second = new int[0];
    private String[] texts = new String[0];

    Reader(byte[] bytes) {
      this.bytes = bytes;
    }

    /// Reads the class file: the header, the constant pool, what the pool names and refers to, the
    /// superclass and the interfaces, then the fields and the methods.
    ClassFile read() {
      if (u4() != MAGIC) {
        throw notAClass();
      }
      // The minor and major versions, which are not checked.
      u2();
      u2();
      int count = u2();
      if (count < 1) {
        throw notAClass();
      }

      pool(count);
      SortedSet<String> classes = classes(count);
      List<Member> members = members(count);
      SortedSet<String> arrayMembers = arrayMembers(count);
      SortedSet<String> handles = handles(count);
      SortedSet<String> callSites = callSites(count);

      // The access flags and `this_class`, which are not checked.
      u2();
      u2();
      SortedSet<String> supertypes = supertypes();
      fields();
      Methods methods = methods();
      var unnamed =
          new Unnamed(arrayMembers, methods.declared(), methods.caught(), handles, callSites);
      return new ClassFile(classes, supertypes, members, unnamed);
    }

    /// The classes the `Class` entries name, each a class name or an array name.
    private SortedSet<String> classes(int count) {
      var classes = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (int index = 1; index < count; index++) {
        if (tags[index] == CLASS_ENTRY) {
          if (!is(first[index], UTF8)) {
            throw notAClass();
          }
          String name = texts[first[index]];
          if (!(CLASS.matcher(name).matches() || ARRAY.matcher(name).matches())) {
            throw notAClass();
          }
          named(name).ifPresent(classes::add);
        }
      }
      return classes;
    }

    /// The classes the superclass and the interfaces name, each a `Class` entry.
    private SortedSet<String> supertypes() {
      var supertypes = new TreeSet<String>(CodePointOrder.INSTANCE);
      int superclass = u2();
      if (superclass != 0) {
        supertype(superclass).ifPresent(supertypes::add);
      }
      int interfaces = u2();
      for (int i = 0; i < interfaces; i++) {
        supertype(u2()).ifPresent(supertypes::add);
      }
      return supertypes;
    }

    /// Reads the constant pool: each entry's tag and fields, and each `Utf8` entry's characters.
    private void pool(int count) {
      tags = new int[count];
      first = new int[count];
      second = new int[count];
      texts = new String[count];
      for (int index = 1; index < count; index++) {
        int tag = u1();
        tags[index] = tag;
        switch (tag) {
          case UTF8 -> texts[index] = utf8(u2());
          case INTEGER, FLOAT -> skip(4);
          case LONG, DOUBLE -> {
            skip(8);
            // The entry takes the next index too, which must be in the pool.
            index++;
            if (index >= count) {
              throw notAClass();
            }
          }
          case CLASS_ENTRY, STRING, METHOD_TYPE, MODULE, PACKAGE -> first[index] = u2();
          case FIELDREF, METHODREF, INTERFACE_METHODREF, NAME_AND_TYPE, DYNAMIC, INVOKE_DYNAMIC -> {
            first[index] = u2();
            second[index] = u2();
          }
          case METHOD_HANDLE -> {
            // The reference kind, which is not checked.
            u1();
            first[index] = u2();
          }
          default -> throw notAClass();
        }
      }
    }

    /// The members the class names, each entry that refers to one pointing at a `Class` entry and a
    /// `NameAndType` entry whose fields are `Utf8` entries.
    private List<Member> members(int count) {
      var members = new ArrayList<Member>();
      for (int index = 1; index < count; index++) {
        if (isMemberEntry(index)) {
          if (!(is(first[index], CLASS_ENTRY) && is(second[index], NAME_AND_TYPE))) {
            throw notAClass();
          }
          int type = second[index];
          if (!(is(first[type], UTF8) && is(second[type], UTF8))) {
            throw notAClass();
          }
          String owner = texts[first[first[index]]];
          // A member of an array class names no member of a class.
          if (CLASS.matcher(owner).matches()) {
            members.add(
                new Member(owner.replace('/', '.'), texts[first[type]], texts[second[type]]));
          }
        }
      }
      return members;
    }

    /// The members the class refers to through an array class, after `members` has checked each
    /// entry's indexes.
    private SortedSet<String> arrayMembers(int count) {
      var members = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (int index = 1; index < count; index++) {
        if (isMemberEntry(index) && ARRAY.matcher(texts[first[first[index]]]).matches()) {
          members.add(member(second[index]));
        }
      }
      return members;
    }

    /// What each `MethodHandle` entry refers to, each pointing at a member entry, after `members`
    /// has checked each member entry's indexes.
    private SortedSet<String> handles(int count) {
      var handles = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (int index = 1; index < count; index++) {
        if (tags[index] == METHOD_HANDLE) {
          int reference = first[index];
          if (!(reference >= 1 && reference < count && isMemberEntry(reference))) {
            throw notAClass();
          }
          handles.add(texts[first[first[reference]]] + "." + member(second[reference]));
        }
      }
      return handles;
    }

    /// The descriptor of each `InvokeDynamic` entry, each pointing at a `NameAndType` entry whose
    /// fields are `Utf8` entries.
    private SortedSet<String> callSites(int count) {
      var callSites = new TreeSet<String>(CodePointOrder.INSTANCE);
      for (int index = 1; index < count; index++) {
        if (tags[index] == INVOKE_DYNAMIC) {
          int type = second[index];
          if (!(is(type, NAME_AND_TYPE) && is(first[type], UTF8) && is(second[type], UTF8))) {
            throw notAClass();
          }
          callSites.add(texts[second[type]]);
        }
      }
      return callSites;
    }

    private boolean isMemberEntry(int index) {
      int tag = tags[index];
      return tag == FIELDREF || tag == METHODREF || tag == INTERFACE_METHODREF;
    }

    /// A `NameAndType` entry as a member's name, a `:` and its descriptor.
    private String member(int type) {
      return texts[first[type]] + ":" + texts[second[type]];
    }

    /// Reads past the fields, none of whose indexes are checked.
    private void fields() {
      int fields = u2();
      for (int i = 0; i < fields; i++) {
        // The access flags, the name and the descriptor.
        skip(6);
        attributes();
      }
    }

    /// The name and descriptor of each method, each the index of a `Utf8` entry, and the classes
    /// the exception handlers of the methods catch.
    private Methods methods() {
      var declared = new TreeSet<String>(CodePointOrder.INSTANCE);
      var caught = new TreeSet<String>(CodePointOrder.INSTANCE);
      int count = u2();
      for (int i = 0; i < count; i++) {
        // The access flags, which are not checked.
        u2();
        int name = u2();
        int descriptor = u2();
        if (!(is(name, UTF8) && is(descriptor, UTF8))) {
          throw notAClass();
        }

        declared.add(texts[name] + ":" + texts[descriptor]);
        caught.addAll(codeHandlers());
      }
      return new Methods(declared, caught);
    }

    /// Reads the attributes of a method, and gives the classes the exception handlers of those
    /// named `Code` catch.
    private SortedSet<String> codeHandlers() {
      var caught = new TreeSet<String>(CodePointOrder.INSTANCE);
      int attributes = u2();
      for (int i = 0; i < attributes; i++) {
        int name = u2();
        int length = attributeLength();
        if (is(name, UTF8) && texts[name].equals(CODE)) {
          caught.addAll(handlers(length));
        } else {
          skip(length);
        }
      }
      return caught;
    }

    /// The classes the exception handlers of a `Code` attribute of a length catch, after reading
    /// past the attribute. It holds the stack and locals sizes, the code, the table of handlers,
    /// and an attributes' count with its attributes, which are not read.
    private SortedSet<String> handlers(int length) {
      if (length > bytes.length - position) {
        throw notAClass();
      }

      int end = position + length;
      // The stack and locals sizes.
      skip(4);
      int codeLength = u4();
      if (codeLength < 0) {
        throw notAClass();
      }
      skip(codeLength);

      var caught = new TreeSet<String>(CodePointOrder.INSTANCE);
      int handlers = u2();
      for (int i = 0; i < handlers; i++) {
        // The range of the code a handler covers and where it starts.
        skip(6);
        catchType(u2()).ifPresent(caught::add);
      }
      if (end - position < 2) {
        throw notAClass();
      }

      position = end;
      return caught;
    }

    /// The class an exception handler catches: the class its `Class` entry names, or
    /// `java.lang.Throwable` when it has no entry and so catches everything.
    private Optional<String> catchType(int index) {
      if (index == 0) {
        return Optional.of(THROWABLE);
      }
      if (!is(index, CLASS_ENTRY)) {
        throw notAClass();
      }

      return named(texts[first[index]]);
    }

    /// Reads past the attributes of a field.
    private void attributes() {
      int attributes = u2();
      for (int i = 0; i < attributes; i++) {
        // The attribute's name, which is not checked.
        u2();
        skip(attributeLength());
      }
    }

    /// An attribute's length, which is at most the bytes any class file this holds has.
    private int attributeLength() {
      int length = u4();
      // The sign bit of a length means more bytes than any class file this holds has.
      if (length < 0) {
        throw notAClass();
      }

      return length;
    }

    /// The class a superclass or superinterface index names, after checking it is a `Class` entry.
    private Optional<String> supertype(int index) {
      if (!is(index, CLASS_ENTRY)) {
        throw notAClass();
      }

      return named(texts[first[index]]);
    }

    /// Whether an index is that of an entry of a tag.
    private boolean is(int index, int tag) {
      return index >= 1 && index < tags.length && tags[index] == tag;
    }

    /// The characters of a `Utf8` entry's bytes, each in one of the forms of modified UTF-8.
    private String utf8(int length) {
      if (length > bytes.length - position) {
        throw notAClass();
      }

      int end = position + length;
      var characters = new StringBuilder(length);
      while (position < end) {
        int x = bytes[position++] & 0xff;
        int character;
        if (x >= 0x01 && x <= 0x7f) {
          character = x;
        } else if ((x & 0xe0) == 0xc0) {
          character = ((x & 0x1f) << 6) | continuation(end);
          // The two-byte form is for U+0000 and U+0080 to U+07FF.
          if (!(character == 0 || character >= 0x80)) {
            throw notAClass();
          }
        } else if ((x & 0xf0) == 0xe0) {
          character = ((x & 0x0f) << 12) | (continuation(end) << 6) | continuation(end);
          // The three-byte form is for U+0800 to U+FFFF.
          if (character < 0x800) {
            throw notAClass();
          }
        } else {
          throw notAClass();
        }
        characters.append((char) character);
      }
      return characters.toString();
    }

    /// The six bits of a continuation byte of a form that ends at or before an offset.
    private int continuation(int end) {
      if (position >= end) {
        throw notAClass();
      }

      int y = bytes[position++] & 0xff;
      if ((y & 0xc0) != 0x80) {
        throw notAClass();
      }
      return y & 0x3f;
    }

    /// Reads one unsigned byte.
    private int u1() {
      if (position >= bytes.length) {
        throw notAClass();
      }

      return bytes[position++] & 0xff;
    }

    private int u2() {
      return (u1() << 8) | u1();
    }

    private int u4() {
      return (u2() << 16) | u2();
    }

    /// Advances over the requested bytes.
    private void skip(int length) {
      if (length > bytes.length - position) {
        throw notAClass();
      }

      position += length;
    }
  }
}
