package org.assemblyengine.engine.render.raster;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;

/// Reads the chunks of a PNG file one at a time, each as its length, type, data and CRC-32. A
/// reader of the whole file calls [#at] from the byte after the signature and moves on by the size
/// of each chunk it was given, and stops when it has what it needs.
public final class PngChunks {
  private static final int CHUNK_OVERHEAD = 12;
  private static final String ENDS_INSIDE = "the file ends inside a chunk";

  private PngChunks() {}

  /// Whether a chunk's CRC-32 must match its type and data.
  public enum CrcCheck {
    CHECKED,
    IGNORED
  }

  /// What the file holds at an offset: a chunk, or the reason it holds none.
  public sealed interface Next permits Chunk, Broken {}

  /// A chunk read from a file: its type and its data, which no one may change.
  public static final class Chunk implements Next {
    private final String type;
    private final byte[] data;

    Chunk(String type, byte[] data) {
      this.type = type;
      this.data = data;
    }

    /// The four letters that name the kind of chunk.
    public String type() {
      return type;
    }

    /// The bytes between the type and the CRC-32.
    public byte[] data() {
      return data;
    }

    /// The count of bytes the chunk takes in the file: its length, type, data and CRC-32.
    public int size() {
      return CHUNK_OVERHEAD + data.length;
    }
  }

  /// A place in a file that holds no whole chunk.
  ///
  /// @param reason why: the file ends inside the chunk, or its CRC-32 is wrong
  public record Broken(String reason) implements Next {}

  /// The chunk of a file that starts at an offset.
  public static Next at(byte[] file, int at, CrcCheck crc) {
    if (file.length - at < CHUNK_OVERHEAD) {
      return new Broken(ENDS_INSIDE);
    }

    long length = ByteBuffer.wrap(file, at, Integer.BYTES).getInt() & 0xFFFFFFFFL;
    if (length > file.length - at - CHUNK_OVERHEAD) {
      return new Broken(ENDS_INSIDE);
    }

    int typeAt = at + Integer.BYTES;
    int dataAt = typeAt + Integer.BYTES;
    int dataEnd = dataAt + (int) length;
    String type = new String(file, typeAt, Integer.BYTES, StandardCharsets.ISO_8859_1);

    if (crc == CrcCheck.CHECKED && !crcMatches(file, typeAt, dataEnd)) {
      return new Broken("the CRC of a " + type + " chunk is wrong");
    }
    return new Chunk(type, Arrays.copyOfRange(file, dataAt, dataEnd));
  }

  /// Whether the CRC-32 stored at the end of a chunk is that of its type and data.
  private static boolean crcMatches(byte[] file, int typeAt, int dataEnd) {
    var crc = new CRC32();
    crc.update(file, typeAt, dataEnd - typeAt);

    return ByteBuffer.wrap(file, dataEnd, Integer.BYTES).getInt() == (int) crc.getValue();
  }
}
