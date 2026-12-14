package org.assemblyengine.engine.render.asset;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import org.assemblyengine.engine.render.raster.RasterProbe;

/// Writes the PNG files of the texture tests: any color type and bit depth, a filter type chosen
/// for each row, and extra chunks, so that a reader is shown each form it must read. The rows are
/// given unfiltered, as the bytes of the pixels after packing.
final class TestPng {
  private final int width;
  private final int height;
  private final int depth;
  private final int type;
  private int interlace;
  private int[] filters = {0};
  private final ByteArrayOutputStream before = new ByteArrayOutputStream();
  private byte[][] rows = new byte[0][];

  /// A file of an image with the header fields given.
  TestPng(int width, int height, int depth, int type) {
    this.width = width;
    this.height = height;
    this.depth = depth;
    this.type = type;
  }

  /// An 8-bit RGBA file of pixels given as `0xAARRGGBB`.
  static TestPng rgba(int width, int height, int... argb) {
    var rows = new byte[height][width * 4];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int pixel = argb[y * width + x];

        rows[y][x * 4] = (byte) (pixel >> 16);
        rows[y][x * 4 + 1] = (byte) (pixel >> 8);
        rows[y][x * 4 + 2] = (byte) pixel;
        rows[y][x * 4 + 3] = (byte) (pixel >>> 24);
      }
    }

    return new TestPng(width, height, 8, 6).rows(rows);
  }

  /// A file whose rows are the bytes given, before filtering.
  TestPng rows(byte[][] unfiltered) {
    this.rows = unfiltered;

    return this;
  }

  /// The filter type of each row, repeated from the first when there are fewer than rows.
  TestPng filters(int... types) {
    this.filters = types;

    return this;
  }

  /// The interlace method byte of the header.
  TestPng interlace(int method) {
    this.interlace = method;

    return this;
  }

  /// A chunk written after the header, such as `PLTE` or `tRNS`.
  TestPng chunk(String type, byte[] data) {
    chunk(before, type, data);

    return this;
  }

  /// Bytes from ints, since a byte literal above 127 needs a cast.
  static byte[] bytes(int... values) {
    var bytes = new byte[values.length];
    for (int i = 0; i < bytes.length; i++) {
      bytes[i] = (byte) values[i];
    }

    return bytes;
  }

  /// The file's bytes.
  byte[] build() {
    var file = new ByteArrayOutputStream();
    file.writeBytes(RasterProbe.signature());

    ByteBuffer header = ByteBuffer.allocate(13);
    header.putInt(width).putInt(height);
    header.put((byte) depth).put((byte) type).put((byte) 0).put((byte) 0).put((byte) interlace);
    chunk(file, "IHDR", header.array());

    file.writeBytes(before.toByteArray());

    chunk(file, "IDAT", compressed());
    chunk(file, "IEND", new byte[0]);

    return file.toByteArray();
  }

  /// The zlib stream of the filtered rows.
  byte[] compressed() {
    int bytesPerPixel = Math.max(1, bitsPerPixel() / 8);
    var filtered = new ByteArrayOutputStream();

    for (int row = 0; row < rows.length; row++) {
      int filter = filters[Math.min(row, filters.length - 1)];
      filtered.write(filter);

      for (int i = 0; i < rows[row].length; i++) {
        int left = i >= bytesPerPixel ? rows[row][i - bytesPerPixel] & 0xFF : 0;
        int above = row > 0 ? rows[row - 1][i] & 0xFF : 0;
        int aboveLeft = row > 0 && i >= bytesPerPixel ? rows[row - 1][i - bytesPerPixel] & 0xFF : 0;

        filtered.write((rows[row][i] & 0xFF) - predicted(filter, left, above, aboveLeft));
      }
    }

    var out = new ByteArrayOutputStream();
    try (var deflater = new Deflater()) {
      deflater.setInput(filtered.toByteArray());
      deflater.finish();

      byte[] buffer = new byte[4096];
      while (!deflater.finished()) {
        out.write(buffer, 0, deflater.deflate(buffer));
      }
    }

    return out.toByteArray();
  }

  private int bitsPerPixel() {
    int channels =
        switch (type) {
          case 0, 3 -> 1;
          case 2 -> 3;
          case 4 -> 2;
          default -> 4;
        };

    return depth * channels;
  }

  private static int predicted(int filter, int left, int above, int aboveLeft) {
    return switch (filter) {
      case 1 -> left;
      case 2 -> above;
      case 3 -> (left + above) / 2;
      case 4 -> paeth(left, above, aboveLeft);
      default -> 0;
    };
  }

  private static int paeth(int a, int b, int c) {
    int p = a + b - c;
    int pa = Math.abs(p - a);
    int pb = Math.abs(p - b);
    int pc = Math.abs(p - c);

    if (pa <= pb && pa <= pc) {
      return a;
    }

    return pb <= pc ? b : c;
  }

  /// Appends a chunk with its CRC.
  static void chunk(ByteArrayOutputStream file, String type, byte[] data) {
    byte[] name = type.getBytes(StandardCharsets.US_ASCII);

    var crc = new CRC32();
    crc.update(name);
    crc.update(data);

    file.writeBytes(ByteBuffer.allocate(4).putInt(data.length).array());
    file.writeBytes(name);
    file.writeBytes(data);
    file.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
  }
}
