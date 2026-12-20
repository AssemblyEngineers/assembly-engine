package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.IntUnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.InflaterInputStream;
import org.junit.jupiter.api.Test;

/// The test that compares renders made on different platforms. No record holds the difference hash
/// of an image, so it computes the hash from the image file's pixels, and pins the hash and the
/// comparison of two renders against the renders fixtures: each comparison case matches, and
/// differs in as many bits, as its row says.
class DhashTest {
  /// The most bits in which the hashes of two matching renders differ.
  private static final int MOST_BITS = 4;

  private static final Pattern ROW =
      Pattern.compile("\\| `([a-z-]+)` \\| (yes|no) \\| (\\d+) \\|.*");

  private static List<Path> casesOf(String kind) throws IOException {
    try (Stream<Path> list = Files.list(RenderFixtures.RENDERS.resolve(kind))) {
      return list.filter(Files::isDirectory).sorted().toList();
    }
  }

  /// The Matches and Distance columns of the comparisons table of the fixtures' README.
  private record Row(boolean matches, int distance) {}

  private static List<Row> rows(List<String> cases) throws IOException {
    List<String> lines =
        Files.readAllLines(RenderFixtures.RENDERS.resolve("README.md"), StandardCharsets.UTF_8);
    var rows = new ArrayList<Row>();

    for (String name : cases) {
      Matcher found =
          lines.stream()
              .map(ROW::matcher)
              .filter(row -> row.matches() && row.group(1).equals(name))
              .findFirst()
              .orElseThrow();
      rows.add(new Row(found.group(2).equals("yes"), Integer.parseInt(found.group(3))));
    }
    return rows;
  }

  /// A rendered entry with the size of its image file's pixels and their difference hash.
  ///
  /// @param entry the entry
  /// @param width the image's width
  /// @param height the image's height
  /// @param hash the difference hash of the image's pixels
  private record Side(RendersFile.Entry.Rendered entry, int width, int height, String hash) {}

  // The rows of an image file: the data of its IDAT chunks inflated. A comparison case may hold an
  // image of another size than a render's, which PngFile does not read.
  private static byte[] rowsOf(byte[] file) throws IOException {
    ByteBuffer chunks = ByteBuffer.wrap(file, 8, file.length - 8);
    var data = new ByteArrayOutputStream();

    while (chunks.hasRemaining()) {
      byte[] body = new byte[chunks.getInt()];
      boolean idat = chunks.getInt() == 0x49444154;
      chunks.get(body);
      chunks.getInt();
      if (idat) {
        data.write(body);
      }
    }

    try (var inflated = new InflaterInputStream(new ByteArrayInputStream(data.toByteArray()))) {
      return inflated.readAllBytes();
    }
  }

  // The side of a comparison case: its one rendered entry, the size its image's header gives and
  // the hash of its pixels.
  private static Side side(Path renders) throws IOException {
    var entry =
        assertInstanceOf(
            RendersFile.Entry.Rendered.class,
            RenderFixtures.manifest(renders).entries().getFirst());

    byte[] file = Files.readAllBytes(renders.resolve(entry.imageName()));
    ByteBuffer size = ByteBuffer.wrap(file, 16, 8);
    int width = size.getInt();
    int height = size.getInt();

    return new Side(entry, width, height, Dhash.of(rowsOf(file), width, height));
  }

  /// Whether two renders match: equal view, camera and frame, equal widths and heights, equal
  /// `fallbacks`, and hashes that differ in at most 4 bits.
  private static boolean matches(Side a, Side b) {
    return a.entry().view().equals(b.entry().view())
        && a.entry().camera().equals(b.entry().camera())
        && a.entry().frame().equals(b.entry().frame())
        && a.width() == b.width()
        && a.height() == b.height()
        && a.entry().counts().fallbacks() == b.entry().counts().fallbacks()
        && Dhash.distance(a.hash(), b.hash()) <= MOST_BITS;
  }

  @Test
  void eachComparisonCaseMatchesAndDiffersInAsManyBitsAsItsRowSays() throws IOException {
    List<Path> cases = casesOf("comparisons");
    List<Row> rows = rows(cases.stream().map(path -> path.getFileName().toString()).toList());

    for (int i = 0; i < cases.size(); i++) {
      Side a = side(cases.get(i).resolve("a/renders"));
      Side b = side(cases.get(i).resolve("b/renders"));

      assertEquals(rows.get(i).matches(), matches(a, b), cases.get(i).toString());
      assertEquals(
          rows.get(i).distance(), Dhash.distance(a.hash(), b.hash()), cases.get(i).toString());
    }

    assertEquals(9, cases.size());
  }

  @Test
  void aGrayImageOfNineBlocksHashesBlockByBlock() {
    // Rows of 9 by 8 blocks of one pixel each, gray falling to the right in even rows and rising in
    // odd rows, so the bits are 1 in even rows and 0 in odd rows.
    int width = 9;
    int height = 8;
    byte[] rows = new byte[height * (1 + width * 3)];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        byte gray = (byte) (y % 2 == 0 ? 200 - x * 10 : 100 + x * 10);
        int at = y * (1 + width * 3) + 1 + x * 3;
        rows[at] = gray;
        rows[at + 1] = gray;
        rows[at + 2] = gray;
      }
    }

    assertEquals("ff00ff00ff00ff00", Dhash.of(rows, width, height));
  }

  // Rows of an image whose pixels are the same gray down a column of pixels, the gray a function of
  // the column.
  private static byte[] grayColumns(int width, int height, IntUnaryOperator grayOfColumn) {
    byte[] rows = new byte[height * (1 + width * 3)];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int at = y * (1 + width * 3) + 1 + x * 3;
        byte gray = (byte) grayOfColumn.applyAsInt(x);
        rows[at] = gray;
        rows[at + 1] = gray;
        rows[at + 2] = gray;
      }
    }
    return rows;
  }

  @Test
  void neighboringBlocksOfEqualMeanSetNoBit() {
    // Equal means are not brighter: a flat image hashes to zero, however wide.
    assertEquals("0000000000000000", Dhash.of(grayColumns(9, 8, x -> 100), 9, 8));
    assertEquals("0000000000000000", Dhash.of(grayColumns(1600, 8, x -> 100), 1600, 8));
  }

  @Test
  void aColumnOfBlocksStartsAtTheFirstPixelWhoseScaledColumnIsIt() {
    // At 1600 pixels wide the second block starts at x 178, since 9 * 177 / 1600 is 0 and
    // 9 * 178 / 1600 is 1. The pixel at x 177 is brighter than the rest and belongs to the first
    // block, so the first block is brighter than the second and no other pair differs.
    byte[] rows = grayColumns(1600, 8, x -> x == 177 ? 200 : 100);

    assertEquals("8080808080808080", Dhash.of(rows, 1600, 8));
  }

  @Test
  void aRowOfBlocksStartsAtTheFirstPixelWhoseScaledRowIsIt() {
    // At 900 pixels high the second row starts at y 113, since 8 * 112 / 900 is 0 and 8 * 113 / 900
    // is 1. The pixel at (0, 112) is brighter than the rest and belongs to the first row, so the
    // first bit, the most significant, is the only one set. Dividing by the integer 900 / 8, which
    // is 112, would put the pixel in the second row and set the ninth bit instead.
    int width = 9;
    int height = 900;
    byte[] rows = new byte[height * (1 + width * 3)];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        int at = y * (1 + width * 3) + 1 + x * 3;
        byte gray = (byte) (x == 0 && y == 112 ? 200 : 100);
        rows[at] = gray;
        rows[at + 1] = gray;
        rows[at + 2] = gray;
      }
    }

    assertEquals("8000000000000000", Dhash.of(rows, width, height));
  }
}
