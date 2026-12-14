package org.assemblyengine.engine.assetbuild;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/// Zip files written entry by entry as given, including entries whose deflate data breaks off after
/// a run of zero bytes of any length, and an entry name twice.
final class RawZip {
  private static final int LOCAL_SIGNATURE = 0x04034b50;
  private static final int CENTRAL_SIGNATURE = 0x02014b50;
  private static final int END_SIGNATURE = 0x06054b50;
  private static final short VERSION = 20;
  private static final short UTF8_NAMES = 0x0800;
  private static final short STORED = 0;
  private static final short DEFLATED = 8;
  private static final int BLOCK = 1 << 16;
  // A block header with the final bit set and the reserved block type, which no inflater accepts.
  private static final byte[] BREAK = {7, 0, 0, 0};

  private RawZip() {}

  /// An entry as it is written.
  static final class Entry {
    private final String name;
    private final short method;
    private final byte[] data;
    private final int crc;
    private final long size;

    private Entry(String name, short method, byte[] data, int crc, long size) {
      this.name = name;
      this.method = method;
      this.data = data;
      this.crc = crc;
      this.size = size;
    }
  }

  /// An entry stored without compression.
  static Entry stored(String name, byte[] bytes) {
    var crc = new CRC32();
    crc.update(bytes);
    return new Entry(name, STORED, bytes, (int) crc.getValue(), bytes.length);
  }

  /// An entry that claims `size` zero bytes and whose deflate data gives that many and then breaks
  /// off, so that an inflater has produced them all when it finds the data cannot be inflated.
  static Entry broken(String name, long size) {
    var data = new ByteArrayOutputStream();
    var buffer = new byte[BLOCK];
    var deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
    try {
      deflater.setInput(new byte[0]);
      byte[] zeros = new byte[BLOCK];
      for (long left = size; left > 0; left -= zeros.length) {
        deflater.setInput(zeros, 0, (int) Math.min(left, zeros.length));
        drain(deflater, buffer, data, Deflater.NO_FLUSH);
      }
      drain(deflater, buffer, data, Deflater.SYNC_FLUSH);
    } finally {
      deflater.end();
    }
    data.writeBytes(BREAK);
    return new Entry(name, DEFLATED, data.toByteArray(), 0, size);
  }

  private static void drain(
      Deflater deflater, byte[] buffer, ByteArrayOutputStream out, int flush) {
    int written;
    do {
      written = deflater.deflate(buffer, 0, buffer.length, flush);
      out.write(buffer, 0, written);
    } while (written == buffer.length || !deflater.needsInput());
  }

  /// The zip file of the entries in order.
  static byte[] write(List<Entry> entries) {
    var file = new ByteArrayOutputStream();
    var directory = new ByteArrayOutputStream();

    for (Entry entry : entries) {
      byte[] name = entry.name.getBytes(StandardCharsets.UTF_8);
      int offset = file.size();
      file.writeBytes(local(entry, name.length));
      file.writeBytes(name);
      file.writeBytes(entry.data);
      directory.writeBytes(central(entry, name.length, offset));
      directory.writeBytes(name);
    }

    int offset = file.size();
    file.writeBytes(directory.toByteArray());
    file.writeBytes(end(entries.size(), directory.size(), offset));
    return file.toByteArray();
  }

  private static byte[] local(Entry entry, int nameLength) {
    return ByteBuffer.allocate(30)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(LOCAL_SIGNATURE)
        .putShort(VERSION)
        .putShort(UTF8_NAMES)
        .putShort(entry.method)
        .putShort((short) 0)
        .putShort((short) 0x21)
        .putInt(entry.crc)
        .putInt(entry.data.length)
        .putInt((int) entry.size)
        .putShort((short) nameLength)
        .putShort((short) 0)
        .array();
  }

  private static byte[] central(Entry entry, int nameLength, int offset) {
    return ByteBuffer.allocate(46)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(CENTRAL_SIGNATURE)
        .putShort(VERSION)
        .putShort(VERSION)
        .putShort(UTF8_NAMES)
        .putShort(entry.method)
        .putShort((short) 0)
        .putShort((short) 0x21)
        .putInt(entry.crc)
        .putInt(entry.data.length)
        .putInt((int) entry.size)
        .putShort((short) nameLength)
        .putShort((short) 0)
        .putShort((short) 0)
        .putShort((short) 0)
        .putShort((short) 0)
        .putInt(0)
        .putInt(offset)
        .array();
  }

  private static byte[] end(int count, int size, int offset) {
    return ByteBuffer.allocate(22)
        .order(ByteOrder.LITTLE_ENDIAN)
        .putInt(END_SIGNATURE)
        .putShort((short) 0)
        .putShort((short) 0)
        .putShort((short) count)
        .putShort((short) count)
        .putInt(size)
        .putInt(offset)
        .putShort((short) 0)
        .array();
  }
}
