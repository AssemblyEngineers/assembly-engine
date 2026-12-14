package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;

/// The bytes of the archive's zip file. Every entry is stored without compression, with the
/// earliest date but one that the format can write and no extra field, comment or data descriptor,
/// so the bytes depend on the entries alone and not on a compressor, a clock or a platform. From
/// 65,535 entries on, the zip64 records that Java's own zip writer adds are written too.
final class ZipLayout {
  /// An entry of the archive.
  ///
  /// @param name the entry's name
  /// @param size the count of bytes the body writes
  /// @param crc the CRC-32 of those bytes
  /// @param body writes the bytes
  record Item(String name, int size, int crc, Body body) {}

  /// The bytes of an entry.
  @FunctionalInterface
  interface Body {
    /// Writes the bytes.
    void writeTo(OutputStream out) throws IOException;
  }

  /// The count of entries from which the zip64 records are written.
  static final int ZIP64_ENTRIES = 65_535;

  private static final int LOCAL_SIGNATURE = 0x04034b50;
  private static final int CENTRAL_SIGNATURE = 0x02014b50;
  private static final int END_SIGNATURE = 0x06054b50;
  private static final int ZIP64_END_SIGNATURE = 0x06064b50;
  private static final int ZIP64_LOCATOR_SIGNATURE = 0x07064b50;
  private static final short VERSION = 10;
  private static final short ZIP64_VERSION = 45;
  private static final short UTF8_NAMES = 0x0800;
  private static final short STORED = 0;
  private static final short NO_TIME = 0;
  // 1980-01-02: the first day the format can write is the one a reader may take for no date at all.
  private static final short DATE = 0x22;
  private static final short NO_EXTRA = 0;
  private static final short NO_COMMENT = 0;
  private static final short FIRST_DISK = 0;
  private static final short NO_ATTRIBUTES = 0;
  private static final int NO_EXTERNAL_ATTRIBUTES = 0;
  private static final int ONE_DISK = 1;
  private static final int LOCAL_HEADER = 30;
  private static final int CENTRAL_HEADER = 46;
  private static final int ZIP64_RECORD = 56;
  private static final int ZIP64_RECORD_REST = 44;
  private static final int ZIP64_LOCATOR = 20;
  private static final int END_RECORD = 22;
  private static final int MAX_COUNT = 0xFFFF;

  private ZipLayout() {}

  /// Writes the zip file of the entries, in the order given.
  static void write(List<Item> items, OutputStream out) throws IOException {
    var offsets = new long[items.size()];
    long offset = 0;

    for (int i = 0; i < items.size(); i++) {
      Item item = items.get(i);
      byte[] name = item.name().getBytes(StandardCharsets.UTF_8);
      offsets[i] = offset;
      out.write(local(item, name.length));
      out.write(name);
      item.body().writeTo(out);
      offset += LOCAL_HEADER + name.length + item.size();
    }

    long directory = offset;
    for (int i = 0; i < items.size(); i++) {
      byte[] name = items.get(i).name().getBytes(StandardCharsets.UTF_8);
      out.write(central(items.get(i), name.length, offsets[i]));
      out.write(name);
      offset += CENTRAL_HEADER + name.length;
    }

    end(items.size(), directory, offset - directory, out);
  }

  /// The local file header of an entry.
  private static byte[] local(Item item, int nameLength) {
    return buffer(LOCAL_HEADER)
        .putInt(LOCAL_SIGNATURE)
        .putShort(VERSION)
        .putShort(UTF8_NAMES)
        .putShort(STORED)
        .putShort(NO_TIME)
        .putShort(DATE)
        .putInt(item.crc())
        .putInt(item.size())
        .putInt(item.size())
        .putShort((short) nameLength)
        .putShort(NO_EXTRA)
        .array();
  }

  /// The central directory file header of an entry whose local header lies at `offset`.
  private static byte[] central(Item item, int nameLength, long offset) {
    return buffer(CENTRAL_HEADER)
        .putInt(CENTRAL_SIGNATURE)
        .putShort(VERSION)
        .putShort(VERSION)
        .putShort(UTF8_NAMES)
        .putShort(STORED)
        .putShort(NO_TIME)
        .putShort(DATE)
        .putInt(item.crc())
        .putInt(item.size())
        .putInt(item.size())
        .putShort((short) nameLength)
        .putShort(NO_EXTRA)
        .putShort(NO_COMMENT)
        .putShort(FIRST_DISK)
        .putShort(NO_ATTRIBUTES)
        .putInt(NO_EXTERNAL_ATTRIBUTES)
        .putInt((int) offset)
        .array();
  }

  /// The records that end the file. The end record holds the real size and offset of the directory
  /// even when its counts are the 0xFFFF that sends a reader to the zip64 records.
  private static void end(int count, long directory, long size, OutputStream out)
      throws IOException {
    boolean zip64 = count >= ZIP64_ENTRIES;
    if (zip64) {
      out.write(zip64Records(count, directory, size));
    }

    short counted = (short) (zip64 ? MAX_COUNT : count);
    out.write(
        buffer(END_RECORD)
            .putInt(END_SIGNATURE)
            .putShort(FIRST_DISK)
            .putShort(FIRST_DISK)
            .putShort(counted)
            .putShort(counted)
            .putInt((int) size)
            .putInt((int) directory)
            .putShort(NO_COMMENT)
            .array());
  }

  /// The zip64 end record and the locator that points back at it.
  private static byte[] zip64Records(int count, long directory, long size) {
    return buffer(ZIP64_RECORD + ZIP64_LOCATOR)
        .putInt(ZIP64_END_SIGNATURE)
        .putLong(ZIP64_RECORD_REST)
        .putShort(ZIP64_VERSION)
        .putShort(ZIP64_VERSION)
        .putInt(FIRST_DISK)
        .putInt(FIRST_DISK)
        .putLong(count)
        .putLong(count)
        .putLong(size)
        .putLong(directory)
        .putInt(ZIP64_LOCATOR_SIGNATURE)
        .putInt(FIRST_DISK)
        .putLong(directory + size)
        .putInt(ONE_DISK)
        .array();
  }

  private static ByteBuffer buffer(int length) {
    return ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
  }
}
