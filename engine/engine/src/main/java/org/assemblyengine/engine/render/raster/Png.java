package org.assemblyengine.engine.render.raster;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/// Writes an image file: an 8-bit RGB PNG without interlace, the data of its rows in one zlib
/// stream that `java.util.zip.Deflater` writes at level 9, split into `IDAT` chunks of 65,536 bytes
/// but the last. Two runs on one platform write the same bytes; another platform's zlib can write
/// other bytes, which is why renders from different platforms are compared by difference hash and
/// not by bytes.
public final class Png {
  /// The number of bytes every PNG file starts with.
  public static final int SIGNATURE_SIZE = 8;

  /// The data bytes of each `IDAT` chunk but the last.
  public static final int IDAT_SIZE = 65_536;

  private static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
  private static final int BIT_DEPTH = 8;
  private static final int COLOR_TYPE_RGB = 2;
  private static final int HEADER_SIZE = 13;

  private Png() {}

  /// Whether a file starts with the PNG signature.
  public static boolean hasSignature(byte[] file) {
    return file.length >= SIGNATURE_SIZE
        && Arrays.equals(file, 0, SIGNATURE_SIZE, SIGNATURE, 0, SIGNATURE_SIZE);
  }

  /// The file for the rows of an image 1600 pixels wide and 900 high, each the filter type byte 0
  /// and then its pixels.
  public static byte[] encode(byte[] rows) {
    byte[] stream = deflate(rows);

    var file = new ByteArrayOutputStream(stream.length + 128);
    file.writeBytes(SIGNATURE);

    ByteBuffer header = ByteBuffer.allocate(HEADER_SIZE);
    header.putInt(Pose.WIDTH).putInt(Pose.HEIGHT);
    header.put((byte) BIT_DEPTH).put((byte) COLOR_TYPE_RGB);
    header.put((byte) 0).put((byte) 0).put((byte) 0);

    chunk(file, "IHDR", header.array());
    for (int from = 0; from < stream.length; from += IDAT_SIZE) {
      chunk(
          file,
          "IDAT",
          Arrays.copyOfRange(stream, from, Math.min(from + IDAT_SIZE, stream.length)));
    }

    chunk(file, "IEND", new byte[0]);
    return file.toByteArray();
  }

  /// The zlib stream of the rows. Level 9 gives the header 78 da, which `PngFile` checks.
  private static byte[] deflate(byte[] rows) {
    try (var deflater = new Deflater(Deflater.BEST_COMPRESSION)) {
      deflater.setInput(rows);
      deflater.finish();

      var stream = new ByteArrayOutputStream(rows.length / 4);
      byte[] buffer = new byte[IDAT_SIZE];
      while (!deflater.finished()) {
        stream.write(buffer, 0, deflater.deflate(buffer));
      }

      return stream.toByteArray();
    }
  }

  /// Appends a chunk: its data's length, its type, the data, and the CRC of the type and the data.
  private static void chunk(ByteArrayOutputStream file, String type, byte[] data) {
    byte[] name = type.getBytes(StandardCharsets.US_ASCII);
    var crc = new CRC32();

    crc.update(name);
    crc.update(data);

    file.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(data.length).array());
    file.writeBytes(name);
    file.writeBytes(data);
    file.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt((int) crc.getValue()).array());
  }
}
