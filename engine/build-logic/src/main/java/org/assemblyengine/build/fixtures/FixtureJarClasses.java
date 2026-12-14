package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Generated;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Transform;

/// Builds data-only component classes and applies the closed class-parser fixture mutations.
final class FixtureJarClasses {
  private FixtureJarClasses() {}

  /// Selects the declared serializer without changing the production ClassFile profile.
  static byte[] generate(Generated generated) {
    return switch (generated.profile()) {
      case CLASSFILE -> classfile(generated);
      case HISTORICAL_VANILLA -> historicalVanilla(generated);
    };
  }

  /// Emits the empty component with the current vanilla pack's ClassFile construction order.
  private static byte[] classfile(Generated generated) {
    var register = MethodTypeDesc.ofDescriptor("(Lorg/assemblyengine/extension/api/Registry;)V");
    return ClassFile.of()
        .build(
            ClassDesc.of(generated.className()),
            builder ->
                builder
                    .withVersion(generated.majorVersion(), 0)
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                    .withInterfaceSymbols(
                        ClassDesc.of("org.assemblyengine.extension.api.Component"))
                    .withMethodBody(
                        ConstantDescs.INIT_NAME,
                        ConstantDescs.MTD_void,
                        ClassFile.ACC_PUBLIC,
                        code ->
                            code.aload(0)
                                .invokespecial(
                                    ConstantDescs.CD_Object,
                                    ConstantDescs.INIT_NAME,
                                    ConstantDescs.MTD_void)
                                .return_())
                    .withMethodBody(
                        "register", register, ClassFile.ACC_PUBLIC, code -> code.return_()));
  }

  /// Serializes the constructor-first pool used by the historical handwritten vanilla generator.
  private static byte[] historicalVanilla(Generated generated) {
    var out = new ByteArrayOutputStream();
    word(out, 0xcafe);
    word(out, 0xbabe);
    word(out, 0);
    word(out, generated.majorVersion());

    int objectConstructor = 1;
    int objectClass = 2;
    int constructorNameAndType = 3;
    int objectName = 4;
    int constructorName = 5;
    int constructorDescriptor = 6;
    int entryClass = 7;
    int entryName = 8;

    int componentClass = 9;
    int componentName = 10;
    int codeName = 11;
    int registerName = 12;
    int registerDescriptor = 13;
    word(out, 14);

    out.write(10);
    word(out, objectClass);
    word(out, constructorNameAndType);
    out.write(7);
    word(out, objectName);
    out.write(12);
    word(out, constructorName);
    word(out, constructorDescriptor);

    utf8(out, "java/lang/Object");
    utf8(out, "<init>");
    utf8(out, "()V");
    out.write(7);
    word(out, entryName);
    utf8(out, generated.className().replace('.', '/'));
    out.write(7);
    word(out, componentName);

    utf8(out, "org/assemblyengine/extension/api/Component");
    utf8(out, "Code");
    utf8(out, "register");
    utf8(out, "(Lorg/assemblyengine/extension/api/Registry;)V");
    word(out, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER);
    word(out, entryClass);
    word(out, objectClass);

    word(out, 1);
    word(out, componentClass);
    word(out, 0);
    word(out, 2);
    byte[] constructor = {
      (byte) 0x2a,
      (byte) 0xb7,
      (byte) (objectConstructor >>> 8),
      (byte) objectConstructor,
      (byte) 0xb1
    };
    historicalMethod(out, constructorName, constructorDescriptor, codeName, 1, 1, constructor);
    historicalMethod(
        out, registerName, registerDescriptor, codeName, 0, 2, new byte[] {(byte) 0xb1});
    word(out, 0);

    return out.toByteArray();
  }

  /// Writes one public method with no exception table or nested code attributes.
  private static void historicalMethod(
      ByteArrayOutputStream out,
      int name,
      int descriptor,
      int codeName,
      int stack,
      int locals,
      byte[] code) {
    word(out, ClassFile.ACC_PUBLIC);
    word(out, name);
    word(out, descriptor);
    word(out, 1);
    word(out, codeName);
    word(out, 0);
    word(out, 12 + code.length);

    word(out, stack);
    word(out, locals);
    word(out, 0);
    word(out, code.length);
    out.writeBytes(code);
    word(out, 0);
    word(out, 0);
  }

  /// Constant strings in this profile are ASCII, so UTF-8 and modified UTF-8 agree.
  private static void utf8(ByteArrayOutputStream out, String text) {
    byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
    out.write(1);
    word(out, bytes.length);
    out.writeBytes(bytes);
  }

  private static void word(ByteArrayOutputStream out, int value) {
    out.write(value >>> 8);
    out.write(value);
  }

  /// Mutations operate on fresh payload bytes, so shared compiler outputs remain immutable.
  static byte[] transform(byte[] source, Transform transform) throws IOException {
    byte[] bytes = source;
    var operands = transform.operands();
    return switch (transform.kind()) {
      case CLASS_MAJOR -> {
        int major = (int) operands.get("major").integer(65535, 65535);
        if (bytes.length == 0) yield bytes;
        require(bytes, 0, 8);
        yield put(bytes, 6, major);
      }
      case NOT_A_CLASS -> malformed(bytes, operands.get("case").text());
      case CALL_OWNER -> {
        var pool = new Pool(bytes);
        yield put(
            bytes,
            pool.methodref(operands.get("method").nonempty()) + 1,
            pool.classEntry(operands.get("owner").nonempty()));
      }
      case JOIN_PARAMETER ->
          replaceUtf8(bytes, operands.get("from").nonempty(), operands.get("to").nonempty());
      case JOIN_BOOTSTRAP -> {
        var pool = new Pool(bytes);
        yield put(
            bytes,
            pool.first(15) + 2,
            pool.index(pool.methodref(operands.get("method").nonempty())));
      }
      case RESIZE_PADDING,
          PART_LOCAL_NAME,
          PART_CRC,
          PART_SIZE,
          DUPLICATE_CLASS,
          DUPLICATE_ENTRY,
          DISTRIBUTION_COMMENT,
          DISTRIBUTION_TRUNCATE,
          DISTRIBUTION_APPEND_ZERO,
          DISTRIBUTION_FLIP,
          DISTRIBUTION_DAMAGED,
          DISTRIBUTION_BROKEN ->
          throw operands.error("archive operation used on class payload");
    };
  }

  /// Preserves each parser refusal as a named operation rather than an arbitrary byte patch.
  private static byte[] malformed(byte[] bytes, String name) throws IOException {
    var pool = new Pool(bytes);
    return switch (name) {
      case "fixture.magic" -> set(bytes, 0, 0xcb);
      case "fixture.cut" -> Arrays.copyOf(bytes, 10 + (pool.end - 10) / 2);
      case "fixture.tag" -> set(bytes, 10, 2);
      case "fixture.overlong" -> set(bytes, pool.utf8("register"), 0xc1, 0xb2);
      case "fixture.zero" -> set(bytes, pool.utf8("register"), 0);
      case "fixture.four_byte" -> set(bytes, pool.utf8("register"), 0xf0, 0x9f, 0x98, 0x80);
      case "fixture.class_name" -> set(bytes, pool.ownName() + 8, '/');
      case "fixture.ref_class" -> {
        int method = pool.first(10);
        yield put(bytes, method + 1, u2(bytes, method + 3));
      }
      case "fixture.nat_name" -> put(bytes, pool.first(12) + 1, pool.index(pool.first(7)));
      case "fixture.superclass" -> put(bytes, pool.end + 4, pool.index(pool.first(1)));
      case "fixture.superinterface" -> put(bytes, pool.end + 8, 0);
      case "fixture.long_last" -> {
        var out = new ByteArrayOutputStream(bytes.length + 9);
        out.write(bytes, 0, pool.end);
        out.write(5);
        out.writeBytes(new byte[8]);
        out.write(bytes, pool.end, bytes.length - pool.end);
        yield put(out.toByteArray(), 8, u2(bytes, 8) + 1);
      }
      case "fixture.handle_reference" -> put(bytes, pool.first(15) + 2, pool.index(pool.first(1)));
      case "fixture.site_type" -> put(bytes, pool.first(18) + 3, pool.index(pool.first(1)));
      case "fixture.methods_cut" -> Arrays.copyOf(bytes, pool.methodsCount());
      case "fixture.method_name" -> put(bytes, pool.methodsCount() + 4, pool.index(pool.first(7)));
      case "fixture.attribute_cut" -> Arrays.copyOf(bytes, pool.methodsCount() + 14);
      default -> throw new IOException("unknown not-a-class mutation " + name);
    };
  }

  /// Replaces exactly one declared UTF-8 constant while preserving every other class byte.
  private static byte[] replaceUtf8(byte[] bytes, String from, String to) throws IOException {
    int at = new Pool(bytes).utf8(from);
    byte[] replacement = to.getBytes(StandardCharsets.UTF_8);
    if (replacement.length > 65535)
      throw new IOException("replacement class constant exceeds 65535 bytes");
    int length = from.getBytes(StandardCharsets.UTF_8).length;
    var out = new ByteArrayOutputStream(bytes.length - length + replacement.length);
    out.write(bytes, 0, at - 2);
    out.write(replacement.length >>> 8);
    out.write(replacement.length);
    out.writeBytes(replacement);
    out.write(bytes, at + length, bytes.length - at - length);
    return out.toByteArray();
  }

  /// Writes the deliberately malformed byte values only after checking their target range.
  private static byte[] set(byte[] bytes, int at, int... values) throws IOException {
    require(bytes, at, values.length);
    for (int index = 0; index < values.length; index++) bytes[at + index] = (byte) values[index];
    return bytes;
  }

  private static byte[] put(byte[] bytes, int at, int value) throws IOException {
    return set(bytes, at, value >>> 8, value);
  }

  private static int u2(byte[] bytes, int at) throws IOException {
    require(bytes, at, 2);
    return (bytes[at] & 255) << 8 | bytes[at + 1] & 255;
  }

  private static void require(byte[] bytes, int at, int length) throws IOException {
    if (at < 0 || length < 0 || at > bytes.length - length)
      throw new IOException("class mutation target lies outside payload at " + at);
  }

  /// Indexes unmodified javac classes solely to locate explicit mutation targets.
  private static final class Pool {
    private final byte[] bytes;
    private final int[] offsets;
    private final int end;

    /// Reads the constant-pool structure before any intentional corruption is introduced.
    Pool(byte[] bytes) throws IOException {
      this.bytes = bytes;
      offsets = new int[u2(bytes, 8)];
      int at = 10;
      for (int index = 1; index < offsets.length; index++) {
        require(bytes, at, 1);
        offsets[index] = at;
        int tag = bytes[at] & 255;
        int length =
            switch (tag) {
              case 1 -> 3 + u2(bytes, at + 1);
              case 3, 4, 9, 10, 11, 12, 17, 18 -> 5;
              case 5, 6 -> 9;
              case 7, 8, 16, 19, 20 -> 3;
              case 15 -> 4;
              default -> throw new IOException("unknown source class constant tag " + tag);
            };
        require(bytes, at, length);
        at += length;
        if (tag == 5 || tag == 6) index++;
      }
      end = at;
    }

    /// Requires one match, so compiler changes cannot silently retarget a mutation.
    int first(int tag) throws IOException {
      for (int at : offsets) {
        if (at != 0 && (bytes[at] & 255) == tag) return at;
      }
      throw new IOException("class has no constant of tag " + tag);
    }

    /// Converts an offset found structurally into its original pool index.
    int index(int offset) throws IOException {
      for (int index = 1; index < offsets.length; index++) {
        if (offsets[index] == offset) return index;
      }
      throw new IOException("class has no constant at " + offset);
    }

    /// Finds a unique UTF-8 value without decoding malformed modified UTF-8.
    int utf8(String text) throws IOException {
      byte[] wanted = text.getBytes(StandardCharsets.UTF_8);
      int found = -1;
      for (int at : offsets) {
        if (at != 0
            && bytes[at] == 1
            && u2(bytes, at + 1) == wanted.length
            && Arrays.equals(bytes, at + 3, at + 3 + wanted.length, wanted, 0, wanted.length)) {
          if (found != -1) throw new IOException("ambiguous UTF-8 mutation target " + text);
          found = at + 3;
        }
      }
      if (found == -1) throw new IOException("class has no UTF-8 mutation target " + text);
      return found;
    }

    /// Pool references must name live slots in the original unmodified source class.
    int offset(int index) throws IOException {
      if (index <= 0 || index >= offsets.length || offsets[index] == 0)
        throw new IOException("invalid source class constant index " + index);
      return offsets[index];
    }

    int ownName() throws IOException {
      int own = offset(u2(bytes, end + 2));
      return offset(u2(bytes, own + 1)) + 3;
    }

    /// Matches a method name uniquely, refusing an overloaded or otherwise ambiguous target.
    int methodref(String name) throws IOException {
      int wanted = utf8(name) - 3;
      int found = -1;
      for (int at : offsets) {
        if (at != 0
            && bytes[at] == 10
            && offset(u2(bytes, offset(u2(bytes, at + 3)) + 1)) == wanted) {
          if (found != -1) throw new IOException("ambiguous Methodref mutation target " + name);
          found = at;
        }
      }
      if (found == -1) throw new IOException("class has no Methodref mutation target " + name);
      return found;
    }

    /// Finds the class constant for an explicit internal or array name.
    int classEntry(String name) throws IOException {
      int wanted = utf8(name) - 3;
      int found = -1;
      for (int index = 1; index < offsets.length; index++) {
        int at = offsets[index];
        if (at != 0 && bytes[at] == 7 && offset(u2(bytes, at + 1)) == wanted) {
          if (found != -1) throw new IOException("ambiguous Class mutation target " + name);
          found = index;
        }
      }
      if (found == -1) throw new IOException("class has no Class mutation target " + name);
      return found;
    }

    /// Walks fields and attributes to locate the method table without reparsing corrupted bytes.
    int methodsCount() throws IOException {
      int at = end + 8 + 2 * u2(bytes, end + 6);
      int fields = u2(bytes, at);
      at += 2;
      for (int field = 0; field < fields; field++) {
        int attributes = u2(bytes, at + 6);
        at += 8;
        for (int attribute = 0; attribute < attributes; attribute++) {
          long length = ((long) u2(bytes, at + 2) << 16) | u2(bytes, at + 4);
          if (length > Integer.MAX_VALUE)
            throw new IOException("source class attribute exceeds mutation range");
          require(bytes, at, 6 + (int) length);
          at += 6 + (int) length;
        }
      }
      return at;
    }
  }
}
