package org.assemblyengine.engine.assetbuild;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/// Zip files for the asset build tests, written with Java's own zip writer, and the same files with
/// the data of an entry damaged so that it cannot be inflated.
final class Jars {
  private static final int LOCAL_SIGNATURE = 0x04034b50;
  private static final int DESCRIPTOR_SIGNATURE = 0x08074b50;
  private static final int LOCAL_HEADER = 30;
  private static final int NAME_LENGTH_AT = 26;
  private static final int BLOCK = 1 << 16;
  // A block header with the final bit set and the reserved block type: no inflater accepts it.
  private static final byte RESERVED_BLOCK = (byte) 0xFF;
  private static final int DAMAGED_TAIL = 8;

  private Jars() {}

  /// The version file of a client jar of this game version.
  static byte[] version(String id) {
    return ("{\"id\":\"" + id + "\"}").getBytes(StandardCharsets.UTF_8);
  }

  /// A zip file of the entries in order, deflated.
  static byte[] zip(Map<String, byte[]> entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }
    }
    return bytes.toByteArray();
  }

  /// A zip file of one entry of `size` zero bytes, which deflate to a few kilobytes.
  static byte[] zeros(String name, long size) throws IOException {
    return zeros(Map.of(), name, size);
  }

  /// A zip file of the entries and then one of `size` zero bytes.
  static byte[] zeros(Map<String, byte[]> before, String name, long size) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> entry : before.entrySet()) {
        zip.putNextEntry(new ZipEntry(entry.getKey()));
        zip.write(entry.getValue());
        zip.closeEntry();
      }

      zip.putNextEntry(new ZipEntry(name));
      byte[] block = new byte[BLOCK];
      for (long left = size; left > 0; left -= block.length) {
        zip.write(block, 0, (int) Math.min(left, block.length));
      }
      zip.closeEntry();
    }
    return bytes.toByteArray();
  }

  /// The zip file with the first byte of the data of the first entry of this name replaced by one
  /// no inflater accepts. The entry is read through its local header, so the zip file still opens.
  static byte[] damaged(byte[] zip, String name) {
    byte[] bytes = zip.clone();

    // The entries are found by the signature of their local header, since a writer that streams
    // leaves their sizes to a descriptor after the data.
    for (int offset = 0; offset + LOCAL_HEADER < bytes.length; offset++) {
      if (le32(bytes, offset) != LOCAL_SIGNATURE) {
        continue;
      }

      int nameLength = le16(bytes, offset + NAME_LENGTH_AT);
      int extraLength = le16(bytes, offset + NAME_LENGTH_AT + 2);
      String found = new String(bytes, offset + LOCAL_HEADER, nameLength, StandardCharsets.UTF_8);
      if (found.equals(name)) {
        bytes[offset + LOCAL_HEADER + nameLength + extraLength] = RESERVED_BLOCK;
        return bytes;
      }
    }
    throw new AssertionError("the entry is not in the zip file: " + name);
  }

  /// A zip file of one entry of `size` zero bytes whose data was damaged at its very end, so that
  /// an inflater has written every byte of the entry when it finds the data cannot be inflated.
  static byte[] zerosDamagedAtTheEnd(String name, long size) throws IOException {
    return zerosDamagedAtTheEnd(Map.of(), name, size);
  }

  /// As [#zerosDamagedAtTheEnd(String, long)], for a zip file that holds the entries before the one
  /// of zero bytes.
  static byte[] zerosDamagedAtTheEnd(Map<String, byte[]> before, String name, long size)
      throws IOException {
    byte[] zip = zeros(before, name, size);

    // The data of the last entry ends where the last descriptor begins.
    int end = -1;
    for (int at = zip.length - 4; at >= 0 && end < 0; at--) {
      if (le32(zip, at) == DESCRIPTOR_SIGNATURE) {
        end = at;
      }
    }
    if (end < 0) {
      throw new AssertionError("the zip file has no data descriptor");
    }

    for (int i = end - DAMAGED_TAIL; i < end; i++) {
      zip[i] = RESERVED_BLOCK;
    }
    return zip;
  }

  private static int le16(byte[] bytes, int at) {
    return Byte.toUnsignedInt(bytes[at]) | Byte.toUnsignedInt(bytes[at + 1]) << 8;
  }

  private static int le32(byte[] bytes, int at) {
    return le16(bytes, at) | le16(bytes, at + 2) << 16;
  }
}
