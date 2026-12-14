package org.assemblyengine.engine.registry.isolation;

import static org.assemblyengine.engine.registry.isolation.ClassPool.CLASS;
import static org.assemblyengine.engine.registry.isolation.ClassPool.FIELDREF;
import static org.assemblyengine.engine.registry.isolation.ClassPool.INTERFACE_METHODREF;
import static org.assemblyengine.engine.registry.isolation.ClassPool.METHODREF;
import static org.assemblyengine.engine.registry.isolation.ClassPool.NAME_AND_TYPE;
import static org.assemblyengine.engine.registry.isolation.ClassPool.u2;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.Test;

/// The class file reader: what a class that reads names, and a refusal for each way a class breaks
/// a structural check.
class ClassFileTest {
  // What a class names through its entries.
  @Test
  void aClassNamesItsClassesSupertypesAndMembers() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int runnable = pool.classEntry("java/lang/Runnable");
    pool.classEntry("[[Ljava/io/File;");
    pool.classEntry("[[I");
    pool.ref(FIELDREF, "java/lang/System", "out", "Ljava/io/PrintStream;");
    pool.ref(METHODREF, "[I", "clone", "()Ljava/lang/Object;");
    pool.ref(INTERFACE_METHODREF, "fixture/Thing", "run", "()V");

    ClassFile file = accepted(pool.build(object, runnable));

    assertEquals(
        List.of(
            "fixture.Thing",
            "java.io.File",
            "java.lang.Object",
            "java.lang.Runnable",
            "java.lang.System"),
        List.copyOf(file.classes()));
    assertEquals(List.of("java.lang.Object", "java.lang.Runnable"), List.copyOf(file.supertypes()));
    assertEquals(
        List.of(
            new ClassFile.Member("java.lang.System", "out", "Ljava/io/PrintStream;"),
            new ClassFile.Member("fixture.Thing", "run", "()V")),
        file.members());
  }

  // Pool entries: an entry of each tag the constant pool table of the class file format gives, each
  // its own length.
  @Test
  void anEntryOfEachTagReads() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int name = pool.utf8("value");

    pool.entry(3, new byte[4]);
    pool.entry(4, new byte[4]);
    pool.wide(5);
    pool.wide(6);

    pool.entry(8, u2(name));
    int type = pool.entry(NAME_AND_TYPE, u2(name), u2(name));
    int member = pool.entry(METHODREF, u2(object), u2(type));
    pool.entry(15, new byte[] {1}, u2(member));
    pool.entry(16, u2(name));
    pool.entry(17, u2(0), u2(name));
    pool.entry(18, u2(0), u2(type));

    pool.entry(19, u2(name));
    pool.entry(20, u2(name));

    assertEquals(List.of("java.lang.Object"), List.copyOf(accepted(pool.build(object)).classes()));
  }

  // What a class reaches other than by naming it: a member through an array class, a method it
  // declares, what a method handle refers to and the descriptor of a dynamic call site.
  @Test
  void aClassGivesWhatItReachesOtherThanByNamingIt() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    pool.ref(METHODREF, "[I", "clone", "()Ljava/lang/Object;");
    pool.ref(METHODREF, "fixture/Thing", "run", "()V");
    pool.handle(pool.member(METHODREF, "[Lfixture/Thing;", "hashCode", "()I"));
    pool.handle(pool.member(INTERFACE_METHODREF, "fixture/Other", "boot", "()V"));
    pool.callSite("(I)Ljava/lang/String;");
    pool.method("run", "()V");
    pool.method("hashCode", "(I)I");

    ClassFile.Unnamed unnamed = accepted(pool.build(object)).unnamed();

    assertEquals(
        List.of("clone:()Ljava/lang/Object;", "hashCode:()I"), List.copyOf(unnamed.arrayMembers()));
    assertEquals(List.of("hashCode:(I)I", "run:()V"), List.copyOf(unnamed.methods()));
    assertEquals(
        List.of("[Lfixture/Thing;.hashCode:()I", "fixture/Other.boot:()V"),
        List.copyOf(unnamed.handles()));
    assertEquals(List.of("(I)Ljava/lang/String;"), List.copyOf(unnamed.callSites()));
  }

  // A method handle refers to a member entry and a dynamic call site to a name and type.
  @Test
  void aHandleOrACallSiteWhoseIndexIsNotItsEntryIsRefused() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int name = pool.utf8("run");
    int type = pool.entry(NAME_AND_TYPE, u2(name), u2(name));
    int member = pool.entry(METHODREF, u2(object), u2(type));

    for (int reference : new int[] {name, type, 0, 99}) {
      var handle = pool.copy();
      handle.handle(reference);
      assertRefused(handle.build(object), "a handle of " + reference);
    }
    var sound = pool.copy();
    sound.handle(member);
    accepted(sound.build(object));

    int noUtf8 = pool.entry(NAME_AND_TYPE, u2(name), u2(object));
    for (int site : new int[] {name, noUtf8, 0, 99}) {
      var callSite = pool.copy();
      callSite.entry(18, u2(0), u2(site));
      assertRefused(callSite.build(object), "a call site of " + site);
    }
  }

  // The fields and the methods follow the interfaces, each with attributes of a four-byte length,
  // and a method's name and descriptor are `Utf8` entries.
  @Test
  void theFieldsAndTheMethodsReadToTheirLastByte() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int name = pool.utf8("run");
    byte[] head = pool.throughInterfaces(object);

    String attribute = "0000" + "00000002" + "abcd";
    String field = "0001" + hex(object) + "0000" + "0001" + attribute;
    String method = "0001" + hex(name) + hex(name) + "0001" + attribute;
    ClassFile read = accepted(tail(head, "0001" + field + "0001" + method));
    assertEquals(List.of("run:run"), List.copyOf(read.unnamed().methods()));

    assertRefused(head, "no field count");
    assertRefused(tail(head, "0000"), "no method count");
    assertRefused(tail(head, "0001" + "0000"), "a field cut");
    assertRefused(tail(head, "0000" + "0001"), "a method cut");
    assertRefused(tail(head, "0000" + "0001" + "0001" + hex(0) + hex(name) + "0000"));
    assertRefused(tail(head, "0000" + "0001" + "0001" + hex(object) + hex(name) + "0000"));
    assertRefused(tail(head, "0000" + "0001" + "0001" + hex(name) + hex(object) + "0000"));
    assertRefused(tail(head, "0000" + "0001" + "0001" + hex(name) + hex(name) + "0001" + "0000"));
    assertRefused(
        tail(
            head, "0000" + "0001" + "0001" + hex(name) + hex(name) + "0001" + "0000" + "00000001"));

    // A length with its top bit set is not a step back.
    String negative = "0001" + hex(name) + hex(name) + "0001" + "0000" + "fffffffc";
    assertRefused(tail(head, "0000" + "0001" + negative + "00000000"), "a negative length");
  }

  // The handlers of a method's `Code` attribute give the class of each catch type, or
  // `java.lang.Throwable` for the catch type 0 of a handler of everything.
  @Test
  void aCodeAttributeGivesTheClassesItsHandlersCatch() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int state = pool.classEntry("java/lang/IllegalStateException");
    int array = pool.classEntry("[Ljava/lang/Exception;");
    int primitives = pool.classEntry("[I");
    pool.methodCatching("run", "()V", state, 0, array, primitives);
    pool.methodCatching("walk", "()V");

    ClassFile.Unnamed unnamed = accepted(pool.build(object)).unnamed();

    assertEquals(
        List.of("java.lang.Exception", "java.lang.IllegalStateException", "java.lang.Throwable"),
        List.copyOf(unnamed.caught()));
    assertEquals(List.of("run:()V", "walk:()V"), List.copyOf(unnamed.methods()));
  }

  // An attribute is a `Code` attribute by its name, and one that is must hold its table of
  // handlers and an attributes' count within its length.
  @Test
  void aCodeAttributeThatCutsItsTableOrNamesNoClassIsRefused() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int name = pool.utf8("run");
    int code = pool.utf8("Code");
    int state = pool.classEntry("java/lang/IllegalStateException");
    byte[] head = pool.throughInterfaces(object);

    // One handler: sizes, a code length of one with its `return`, a table of one entry and an
    // attributes' count of none, which is 21 bytes.
    String body = "0000" + "0001" + "00000001" + "b1" + "0001" + "0000" + "0001" + "0000";
    String sound = method(name, code, 21, body + hex(state) + "0000");
    ClassFile read = accepted(tail(head, "0000" + "0001" + sound));
    assertEquals(List.of("java.lang.IllegalStateException"), List.copyOf(read.unnamed().caught()));

    // Bytes the attributes' count leaves over are skipped, and another name's are no code.
    String spare = method(name, code, 23, body + hex(state) + "0000" + "abcd");
    assertEquals(
        List.of("java.lang.IllegalStateException"),
        List.copyOf(accepted(tail(head, "0000" + "0001" + spare)).unnamed().caught()));
    String other = method(name, name, 21, body + hex(object) + "0000");
    assertEquals(
        List.of(), List.copyOf(accepted(tail(head, "0000" + "0001" + other)).unnamed().caught()));

    String notAClass = method(name, code, 21, body + hex(name) + "0000");
    assertRefused(tail(head, "0000" + "0001" + notAClass), "a catch type that is no class");
    String noCount = method(name, code, 20, body + hex(state) + "00");
    assertRefused(tail(head, "0000" + "0001" + noCount), "half an attributes' count");
    String cut = method(name, code, 12, body + hex(state) + "0000");
    assertRefused(tail(head, "0000" + "0001" + cut), "a table cut by the length");
    String past = method(name, code, 21, body + hex(state));
    assertRefused(tail(head, "0000" + "0001" + past), "a length past the end");
    String negative = method(name, code, 21, "0000" + "0001" + "80000000" + "00".repeat(13));
    assertRefused(tail(head, "0000" + "0001" + negative), "a negative code length");
  }

  // A method of a name and descriptor with one attribute of a name, a length and bytes.
  private static String method(int name, int attribute, int length, String bytes) {
    return "0001"
        + hex(name)
        + hex(name)
        + "0001"
        + hex(attribute)
        + "%08x".formatted(length)
        + bytes;
  }

  private static byte[] tail(byte[] head, String hex) {
    byte[] rest = HexFormat.of().parseHex(hex);
    byte[] all = Arrays.copyOf(head, head.length + rest.length);
    System.arraycopy(rest, 0, all, head.length, rest.length);
    return all;
  }

  private static String hex(int index) {
    return HexFormat.of().formatHex(u2(index));
  }

  // Text entries: U+0000 in its two-byte form and U+1F600 as two surrogates in three-byte forms.
  @Test
  void modifiedUtf8Reads() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int nul = pool.utf8Bytes(HexFormat.of().parseHex("61c08062"));
    int face = pool.utf8Bytes(HexFormat.of().parseHex("eda0bdedb880"));
    pool.entry(CLASS, u2(nul));
    pool.entry(CLASS, u2(face));

    assertEquals(
        List.of("a\u0000b", "java.lang.Object", "😀"),
        List.copyOf(accepted(pool.build(object)).classes()));
  }

  // The header and the pool.
  @Test
  void aClassThatBreaksTheHeaderOrThePoolIsRefused() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    byte[] good = pool.build(object);
    accepted(good);

    assertRefused(new byte[0]);
    assertRefused(Arrays.copyOf(good, 3));
    assertRefused(withByte(good, 0, 0xcb));
    // A constant_pool_count of 0.
    assertRefused(withByte(withByte(good, 8, 0), 9, 0));
    assertRefused(Arrays.copyOf(good, 9));
    // Cut inside the first Utf8 entry's bytes.
    assertRefused(Arrays.copyOf(good, 14));
    for (int tag : new int[] {0, 2, 13, 14, 21, 255}) {
      var other = new ClassPool();
      int entry = other.classEntry("java/lang/Object");
      other.entry(tag, u2(entry));
      assertRefused(other.build(entry), String.valueOf(tag));
    }

    // A Long as the last entry, whose second index is past the pool.
    var last = new ClassPool();
    int lastObject = last.classEntry("java/lang/Object");
    last.entry(5, new byte[8]);
    assertRefused(last.build(lastObject));
  }

  // Text entries: each byte sequence that is no form, or a form outside its range.
  @Test
  void aUtf8EntryThatIsNotModifiedUtf8IsRefused() {
    for (String hex :
        List.of(
            "00",
            "80",
            "c1b2",
            "c080c0",
            "c3",
            "c341",
            "e08080",
            "e0a0",
            "edbf41",
            "f09f9880",
            "ff")) {
      var pool = new ClassPool();
      int object = pool.classEntry("java/lang/Object");
      pool.utf8Bytes(HexFormat.of().parseHex(hex));
      assertRefused(pool.build(object), hex);
    }
  }

  // Class entries.
  @Test
  void aClassEntryThatNamesNoClassOrArrayIsRefused() {
    for (String name :
        List.of(
            "", "a//b", "/a", "a/", "a.b", "a;b", "a[b", "[", "[V", "[L;", "[Lx", "[La.b;", "[La;x",
            "x[I")) {
      var pool = new ClassPool();
      int object = pool.classEntry("java/lang/Object");
      pool.classEntry(name);
      assertRefused(pool.build(object), name);
    }

    // A name_index of no entry, and one of the Class entry before it.
    for (int index : new int[] {0, 2, 99}) {
      var pool = new ClassPool();
      int object = pool.classEntry("java/lang/Object");
      pool.entry(CLASS, u2(index));
      assertRefused(pool.build(object), String.valueOf(index));
    }
  }

  // Member entries.
  @Test
  void aMemberEntryWhoseIndexesAreNotItsEntriesIsRefused() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int name = pool.utf8("now");
    int descriptor = pool.utf8("()J");
    int type = pool.entry(NAME_AND_TYPE, u2(name), u2(descriptor));
    accepted(withEntry(pool, METHODREF, object, type));

    assertRefused(withEntry(pool, METHODREF, name, type));
    assertRefused(withEntry(pool, FIELDREF, object, name));
    assertRefused(withEntry(pool, INTERFACE_METHODREF, 0, type));
    assertRefused(withEntry(pool, METHODREF, object, 99));

    int classAsName = pool.entry(NAME_AND_TYPE, u2(object), u2(descriptor));
    assertRefused(withEntry(pool, METHODREF, object, classAsName));
    int missingDescriptor = pool.entry(NAME_AND_TYPE, u2(name), u2(0));
    assertRefused(withEntry(pool, METHODREF, object, missingDescriptor));
  }

  // Supertypes.
  @Test
  void aSupertypeThatIsNotAClassEntryIsRefused() {
    var pool = new ClassPool();
    int object = pool.classEntry("java/lang/Object");
    int text = pool.utf8("java/lang/Runnable");
    accepted(pool.build(0));

    assertRefused(pool.build(text));
    assertRefused(pool.build(99));
    assertRefused(pool.build(object, 0));
    assertRefused(pool.build(object, text));
    byte[] cut = pool.build(object, object);
    assertRefused(Arrays.copyOf(cut, cut.length - 1));
  }

  private static void assertRefused(byte[] bytes) {
    assertRefused(bytes, HexFormat.of().formatHex(bytes));
  }

  private static void assertRefused(byte[] bytes, String what) {
    var refused = assertInstanceOf(Reading.Refused.class, ClassFile.read(bytes), what);
    assertEquals(Cause.NOT_A_CLASS, refused.refusal().cause(), what);
  }

  private static ClassFile accepted(byte[] bytes) {
    return ((Reading.Accepted<ClassFile>) ClassFile.read(bytes)).value();
  }

  private static byte[] withByte(byte[] bytes, int at, int value) {
    byte[] changed = bytes.clone();
    changed[at] = (byte) value;
    return changed;
  }

  // The pool's class with one more member entry, from a copy so the pool stays as it was.
  private static byte[] withEntry(ClassPool pool, int tag, int owner, int type) {
    ClassPool copy = pool.copy();
    copy.entry(tag, u2(owner), u2(type));
    return copy.build(0);
  }
}
