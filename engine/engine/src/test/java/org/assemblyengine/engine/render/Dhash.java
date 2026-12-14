package org.assemblyengine.engine.render;

import java.util.HexFormat;

/// The difference hash of an image: 64 bits, one for each pair of neighboring blocks in a grid of 9
/// by 8 blocks of pixels, set when the left block is brighter. Every step is integer arithmetic, so
/// the hash is the same on every platform for the same pixels.
final class Dhash {
  private static final int COLUMNS = 9;
  private static final int ROWS = 8;

  private Dhash() {}

  /// The hash as 16 lowercase hexadecimal digits, of an image's rows: each the filter type byte and
  /// then the pixels as red, green and blue.
  static String of(byte[] rows, int width, int height) {
    long[] sums = new long[COLUMNS * ROWS];
    long[] counts = new long[COLUMNS * ROWS];
    int stride = 1 + width * 3;

    for (int y = 0; y < height; y++) {
      int row = ROWS * y / height;
      for (int x = 0; x < width; x++) {
        int at = y * stride + 1 + x * 3;
        // The weights are the luma weights in thousandths, so the gray is exact.
        long gray =
            299L * (rows[at] & 0xFF) + 587L * (rows[at + 1] & 0xFF) + 114L * (rows[at + 2] & 0xFF);
        int block = row * COLUMNS + COLUMNS * x / width;
        sums[block] += gray;
        counts[block]++;
      }
    }

    long hash = 0;
    for (int row = 0; row < ROWS; row++) {
      for (int column = 0; column < COLUMNS - 1; column++) {
        int left = row * COLUMNS + column;
        // The means compare as sum(left) / count(left) > sum(right) / count(right),
        // cross-multiplied.
        boolean brighter = sums[left] * counts[left + 1] > sums[left + 1] * counts[left];
        hash = hash << 1 | (brighter ? 1 : 0);
      }
    }

    return HexFormat.of().toHexDigits(hash);
  }

  /// The count of bits in which two hashes of 16 hexadecimal digits differ.
  static int distance(String a, String b) {
    return Long.bitCount(HexFormat.fromHexDigitsToLong(a) ^ HexFormat.fromHexDigitsToLong(b));
  }
}
