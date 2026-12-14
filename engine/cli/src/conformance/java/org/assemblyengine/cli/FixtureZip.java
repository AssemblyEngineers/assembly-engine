package org.assemblyengine.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;

/// Writes a zip file of entries that Java's own zip writer refuses: an entry name there twice, and
/// an entry of a run of zero bytes too long to hold in memory, which is deflated as it is produced.
/// Every entry is deflated, so a jar of zero bytes nested in a jar is as small as its content
/// allows.
final class FixtureZip {
  private static final int LOCAL_SIGNATURE = 0x04034b50;
  private static final int CENTRAL_SIGNATURE = 0x02014b50;
  private static final int END_SIGNATURE = 0x06054b50;
  private static final short VERSION = 20;
  private static final short UTF8_NAMES = 0x0800;
  private static final short DEFLATED = 8;
  private static final int BLOCK = 1 << 20;

  private FixtureZip() {}

  /// The bytes of an entry.
  sealed interface Content {}

  /// Bytes written out.
  static final class Bytes implements Content {
    private final byte[] bytes;

    Bytes(byte[] bytes) {
      this.bytes = bytes.clone();
    }

    byte[] bytes() {
      return bytes;
    }
  }

  /// A run of zero bytes.
  ///
  /// @param count how many
  record Zeros(long count) implements Content {}

  /// An entry of a zip file.
  ///
  /// @param name the entry's name
  /// @param content what it holds
  record Entry(String name, Content content) {}

  /// The zip file of the entries, in the order given, names twice included.
  static byte[] write(List<Entry> entries) throws IOException {
    var file = new ByteArrayOutputStream();
    var directory = new ByteArrayOutputStream();

    for (Entry entry : entries) {
      byte[] name = entry.name().getBytes(StandardCharsets.UTF_8);
      Packed packed = pack(entry.content());
      int offset = file.size();

      file.write(header(LOCAL_SIGNATURE, false, packed, name.length, offset));
      file.write(name);
      packed.data().writeTo(file);
      directory.write(header(CENTRAL_SIGNATURE, true, packed, name.length, offset));
      directory.write(name);
    }

    int offset = file.size();
    file.write(directory.toByteArray());
    file.write(end(entries.size(), directory.size(), offset));
    return file.toByteArray();
  }

  /// An entry deflated.
  private record Packed(ByteArrayOutputStream data, int crc, int size) {}

  private static Packed pack(Content content) throws IOException {
    var crc = new CRC32();
    var data = new ByteArrayOutputStream();
    long size = 0;

    // A zip entry holds raw deflate data, without the wrapper that carries a header and a checksum.
    try (var deflater = new Deflater(Deflater.BEST_SPEED, true);
        var deflating = new DeflaterOutputStream(data, deflater)) {
      switch (content) {
        case Bytes bytes -> {
          crc.update(bytes.bytes());
          deflating.write(bytes.bytes());
          size = bytes.bytes().length;
        }
        case Zeros(var count) -> {
          byte[] block = new byte[(int) Math.min(count, BLOCK)];
          for (long left = count; left > 0; left -= block.length) {
            int length = (int) Math.min(left, block.length);
            crc.update(block, 0, length);
            deflating.write(block, 0, length);
          }
          size = count;
        }
      }
    }
    return new Packed(data, (int) crc.getValue(), (int) size);
  }

  private static byte[] header(
      int signature, boolean central, Packed packed, int nameLength, int offset) {
    ByteBuffer header =
        ByteBuffer.allocate(central ? 46 : 30).order(ByteOrder.LITTLE_ENDIAN).putInt(signature);
    if (central) {
      header.putShort(VERSION);
    }
    header
        .putShort(VERSION)
        .putShort(UTF8_NAMES)
        .putShort(DEFLATED)
        .putShort((short) 0)
        .putShort((short) 0x22)
        .putInt(packed.crc())
        .putInt(packed.data().size())
        .putInt(packed.size())
        .putShort((short) nameLength)
        .putShort((short) 0);
    if (central) {
      header.putShort((short) 0).putShort((short) 0).putShort((short) 0).putInt(0).putInt(offset);
    }
    return header.array();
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
