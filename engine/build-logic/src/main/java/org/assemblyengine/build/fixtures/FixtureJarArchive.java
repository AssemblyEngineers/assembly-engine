package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Descriptor;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Metadata;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Transform;

/// Serializes exact ZIP metadata and performs only the named malformed envelope operations.
final class FixtureJarArchive {
  private FixtureJarArchive() {}

  /// Payload bytes are already compiled and mutated before their archive envelope is constructed.
  record Payload(String name, byte[] bytes, Metadata metadata) {}

  /// Encoded entries retain both the uncompressed bytes and the one computed compressed payload.
  private record Encoded(Payload payload, byte[] name, byte[] compressed, long crc, int local) {}

  /// A generated ZIP entry's offsets locate explicit mutations without sharing any oracle reader.
  private record Location(String name, int central, int local) {}

  /// Writes ZIP32 headers directly, preserving dates and extras without timezone conversion.
  static byte[] write(List<Payload> payloads, String commentHex) throws IOException {
    if (payloads.size() > 65535) throw new IOException("fixture archive exceeds ZIP32 entry count");
    var out = new ByteArrayOutputStream();
    List<Encoded> entries = new ArrayList<>();
    for (Payload payload : payloads) {
      Metadata metadata = payload.metadata();
      byte[] name = payload.name().getBytes(StandardCharsets.UTF_8);
      byte[] data = payload.bytes();
      byte[] compressed = metadata.method() == 0 ? data : deflate(data);
      var checksum = new CRC32();
      checksum.update(data);
      var encoded = new Encoded(payload, name, compressed, checksum.getValue(), out.size());
      entries.add(encoded);
      local(out, encoded);
    }
    int directory = out.size();
    for (Encoded entry : entries) central(out, entry);
    int size = out.size() - directory;
    byte[] comment = HexFormat.of().parseHex(commentHex);
    u4(out, 0x06054b50L);
    u2(out, 0);
    u2(out, 0);
    u2(out, entries.size());
    u2(out, entries.size());
    u4(out, size);
    u4(out, directory);
    u2(out, comment.length);
    out.writeBytes(comment);
    return out.toByteArray();
  }

  /// Local headers use zeros only when the recipe declares a data descriptor.
  private static void local(ByteArrayOutputStream out, Encoded entry) {
    Metadata metadata = entry.payload().metadata();
    byte[] extra = HexFormat.of().parseHex(metadata.localExtra());
    u4(out, 0x04034b50L);
    u2(out, metadata.needed());
    u2(out, metadata.flags());
    u2(out, metadata.method());
    u2(out, metadata.dosTime());
    u2(out, metadata.dosDate());
    if (metadata.descriptor() == Descriptor.NONE) sizes(out, entry);
    else {
      u4(out, 0);
      u4(out, 0);
      u4(out, 0);
    }
    u2(out, entry.name().length);
    u2(out, extra.length);
    out.writeBytes(entry.name());
    out.writeBytes(extra);
    out.writeBytes(entry.compressed());
    if (metadata.descriptor() != Descriptor.NONE) {
      if (metadata.descriptor() == Descriptor.SIGNED) u4(out, 0x08074b50L);
      sizes(out, entry);
    }
  }

  /// Central headers compute only integrity and placement fields, leaving all recorded metadata
  /// exact.
  private static void central(ByteArrayOutputStream out, Encoded entry) {
    Metadata metadata = entry.payload().metadata();
    byte[] extra = HexFormat.of().parseHex(metadata.centralExtra());
    byte[] comment = HexFormat.of().parseHex(metadata.comment());
    u4(out, 0x02014b50L);
    u2(out, metadata.madeBy());
    u2(out, metadata.needed());
    u2(out, metadata.flags());
    u2(out, metadata.method());
    u2(out, metadata.dosTime());
    u2(out, metadata.dosDate());
    sizes(out, entry);
    u2(out, entry.name().length);
    u2(out, extra.length);
    u2(out, comment.length);
    u2(out, 0);
    u2(out, metadata.internalAttributes());
    u4(out, metadata.externalAttributes());
    u4(out, entry.local());
    out.writeBytes(entry.name());
    out.writeBytes(extra);
    out.writeBytes(comment);
  }

  private static void sizes(ByteArrayOutputStream out, Encoded entry) {
    u4(out, entry.crc());
    u4(out, entry.compressed().length);
    u4(out, entry.payload().bytes().length);
  }

  /// Raw DEFLATE uses the same compression profile as the fixture source compiler tool.
  private static byte[] deflate(byte[] bytes) {
    try (var deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true)) {
      deflater.setInput(bytes);
      deflater.finish();
      var out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer));
      return out.toByteArray();
    }
  }

  /// Distribution mutations preserve deliberately advertised digests instead of repairing
  /// identities.
  static byte[] transform(byte[] bytes, Transform transform) throws IOException {
    var operands = transform.operands();
    return switch (transform.kind()) {
      case DUPLICATE_CLASS ->
          duplicate(bytes, operands.get("entry").nonempty(), operands.get("name").nonempty());
      case DUPLICATE_ENTRY -> {
        String name = operands.get("entry").nonempty();
        yield duplicate(bytes, name, name);
      }
      case PART_LOCAL_NAME -> {
        Location entry = target(bytes, operands.get("entry").nonempty());
        byte[] name = operands.get("localName").nonempty().getBytes(StandardCharsets.UTF_8);
        if (name.length != u2(bytes, entry.local() + 26))
          throw operands.error("local-name mutation must preserve byte length");
        byte[] changed = bytes.clone();
        System.arraycopy(name, 0, changed, entry.local() + 30, name.length);
        yield changed;
      }
      case PART_CRC -> {
        Location entry = target(bytes, operands.get("entry").nonempty());
        long crc = operands.get("value").integer(0, 0xffffffffL);
        byte[] changed = bytes.clone();
        put4(changed, entry.local() + 14, crc);
        put4(changed, entry.central() + 16, crc);
        yield changed;
      }
      case PART_SIZE -> {
        Location entry = target(bytes, operands.get("entry").nonempty());
        byte[] changed = bytes.clone();
        put4(changed, entry.central() + 24, operands.get("size").integer(0, 0xffffffffL));
        yield changed;
      }
      case DISTRIBUTION_COMMENT -> {
        int end = end(bytes);
        byte[] comment = HexFormat.of().parseHex(operands.get("comment").hex());
        byte[] changed = Arrays.copyOf(bytes, end + 22 + comment.length);
        changed[end + 20] = (byte) comment.length;
        changed[end + 21] = (byte) (comment.length >>> 8);
        System.arraycopy(comment, 0, changed, end + 22, comment.length);
        yield changed;
      }
      case DISTRIBUTION_TRUNCATE -> {
        int length = (int) operands.get("size").integer(100, 100);
        if (bytes.length < length) throw operands.error("archive too short to truncate");
        yield Arrays.copyOf(bytes, length);
      }
      case DISTRIBUTION_APPEND_ZERO -> Arrays.copyOf(bytes, Math.addExact(bytes.length, 1));
      case DISTRIBUTION_FLIP -> {
        int offset = (int) operands.get("offset").integer(10, 10);
        int xor = (int) operands.get("xor").integer(1, 1);
        require(bytes, offset, 1);
        byte[] changed = bytes.clone();
        changed[offset] ^= (byte) xor;
        yield changed;
      }
      case DISTRIBUTION_DAMAGED -> "damaged\n".getBytes(StandardCharsets.UTF_8);
      case DISTRIBUTION_BROKEN ->
          "this is not a jar, and it is longer than the shortest zip file\n"
              .getBytes(StandardCharsets.UTF_8);
      case CLASS_MAJOR, NOT_A_CLASS, CALL_OWNER, JOIN_PARAMETER, JOIN_BOOTSTRAP, RESIZE_PADDING ->
          throw operands.error("class or padding operation used on complete archive");
    };
  }

  /// Appends the same encoded payload under the declared name, preserving all original entry bytes.
  private static byte[] duplicate(byte[] bytes, String source, String destination)
      throws IOException {
    Location entry = target(bytes, source);
    byte[] name = destination.getBytes(StandardCharsets.UTF_8);
    if (destination.indexOf('\0') >= 0 || name.length > 65535)
      throw new IOException("invalid duplicate ZIP entry name");
    int end = end(bytes);
    int count = u2(bytes, end + 10);
    if (count == 65535) throw new IOException("fixture archive exceeds ZIP32 entry count");

    int directory = Math.toIntExact(u4(bytes, end + 16));
    int originalName = u2(bytes, entry.central() + 28);
    int localName = u2(bytes, entry.local() + 26);
    int localLength =
        30
            + localName
            + u2(bytes, entry.local() + 28)
            + Math.toIntExact(u4(bytes, entry.central() + 20));
    if ((u2(bytes, entry.central() + 8) & 8) != 0) {
      int descriptor = entry.local() + localLength;
      localLength += u4(bytes, descriptor) == 0x08074b50L ? 16 : 12;
    }
    require(bytes, entry.local(), localLength);
    int centralLength =
        46 + originalName + u2(bytes, entry.central() + 30) + u2(bytes, entry.central() + 32);
    require(bytes, entry.central(), centralLength);

    int addedLocal = localLength - localName + name.length;
    int addedCentral = centralLength - originalName + name.length;
    var out =
        new ByteArrayOutputStream(
            Math.addExact(bytes.length, Math.addExact(addedLocal, addedCentral)));
    out.write(bytes, 0, directory);
    out.write(bytes, entry.local(), 26);
    u2(out, name.length);
    out.write(bytes, entry.local() + 28, 2);
    out.writeBytes(name);
    out.write(bytes, entry.local() + 30 + localName, localLength - 30 - localName);

    out.write(bytes, directory, end - directory);
    out.write(bytes, entry.central(), 28);
    u2(out, name.length);
    out.write(bytes, entry.central() + 30, 12);
    u4(out, directory);
    out.writeBytes(name);
    out.write(bytes, entry.central() + 46 + originalName, centralLength - 46 - originalName);

    u4(out, 0x06054b50L);
    out.write(bytes, end + 4, 4);
    u2(out, count + 1);
    u2(out, count + 1);
    u4(out, u4(bytes, end + 12) + addedCentral);
    u4(out, directory + addedLocal);
    out.write(bytes, end + 20, bytes.length - end - 20);
    return out.toByteArray();
  }

  /// Locates exactly one generated entry; duplicate-name fixtures cannot be mutated ambiguously.
  private static Location target(byte[] bytes, String name) throws IOException {
    int end = end(bytes);
    int count = u2(bytes, end + 10);
    int at = Math.toIntExact(u4(bytes, end + 16));
    Location found = null;
    for (int index = 0; index < count; index++) {
      require(bytes, at, 46);
      if (u4(bytes, at) != 0x02014b50L)
        throw new IOException("missing generated ZIP central header");
      int length = u2(bytes, at + 28);
      require(bytes, at + 46, length);
      String held = new String(bytes, at + 46, length, StandardCharsets.UTF_8);
      if (held.equals(name)) {
        if (found != null) throw new IOException("ambiguous ZIP mutation entry " + name);
        int local = Math.toIntExact(u4(bytes, at + 42));
        require(bytes, local, 30);
        if (u4(bytes, local) != 0x04034b50L)
          throw new IOException("missing generated ZIP local header");
        found = new Location(name, at, local);
      }
      at += 46 + length + u2(bytes, at + 30) + u2(bytes, at + 32);
    }
    if (found == null) throw new IOException("missing ZIP mutation entry " + name);
    return found;
  }

  /// The end record must terminate the generated sound archive before named corruption is applied.
  private static int end(byte[] bytes) throws IOException {
    for (int at = bytes.length - 22; at >= Math.max(0, bytes.length - 65557); at--) {
      if (u4(bytes, at) == 0x06054b50L && at + 22 + u2(bytes, at + 20) == bytes.length) return at;
    }
    throw new IOException("named ZIP mutation requires a complete generated ZIP envelope");
  }

  private static void u2(ByteArrayOutputStream out, long value) {
    out.write((int) value);
    out.write((int) (value >>> 8));
  }

  private static void u4(ByteArrayOutputStream out, long value) {
    u2(out, value);
    u2(out, value >>> 16);
  }

  private static int u2(byte[] bytes, int at) throws IOException {
    require(bytes, at, 2);
    return (bytes[at] & 255) | (bytes[at + 1] & 255) << 8;
  }

  private static long u4(byte[] bytes, int at) throws IOException {
    return u2(bytes, at) | (long) u2(bytes, at + 2) << 16;
  }

  /// Mutations never resize unknown fields or wrap unsigned ZIP values silently.
  private static void put4(byte[] bytes, int at, long value) throws IOException {
    require(bytes, at, 4);
    for (int index = 0; index < 4; index++) bytes[at + index] = (byte) (value >>> (8 * index));
  }

  private static void require(byte[] bytes, int at, int length) throws IOException {
    if (at < 0 || length < 0 || at > bytes.length - length)
      throw new IOException("ZIP mutation target outside generated archive at " + at);
  }
}
