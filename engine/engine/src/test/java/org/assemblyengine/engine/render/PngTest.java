package org.assemblyengine.engine.render;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.raster.Png;
import org.assemblyengine.engine.render.raster.Pose;
import org.assemblyengine.engine.render.raster.RasterProbe;
import org.junit.jupiter.api.Test;

/// Pins the image file: what the writer writes follows the encoding the reader checks (chunks,
/// header, `IDAT` sizes, zlib stream and rows), and the reader takes the stand-in images of the
/// renders fixtures as each case says, refusing the five that break one of those rules at that rule
/// and no other.
class PngTest {
  private static final int ROW = 1 + Pose.WIDTH * 3;
  // The type IDAT as a number.
  private static final int IDAT = 0x49444154;

  // The image of a gradient: a different byte in every row and column, so a compressor has work.
  private static byte[] gradient() {
    byte[] rows = new byte[Pose.HEIGHT * ROW];

    for (int y = 0; y < Pose.HEIGHT; y++) {
      for (int x = 0; x < Pose.WIDTH * 3; x++) {
        rows[y * ROW + 1 + x] = (byte) (x * 7 + y * 13);
      }
    }
    return rows;
  }

  @Test
  void whatTheWriterWritesIsReadBackAndFollowsTheEncoding() {
    byte[] rows = gradient();

    byte[] file = Png.encode(rows);

    var reading = (Reading.Accepted<byte[]>) PngFile.read(file);
    assertArrayEquals(rows, reading.value());

    // The signature, then IHDR at offset 8 with width 1600, height 900, 8 bits, color type 2.
    assertArrayEquals(RasterProbe.signature(), Arrays.copyOf(file, 8));

    ByteBuffer header = ByteBuffer.wrap(file, 8, 25);
    assertEquals(13, header.getInt());
    assertEquals(0x49484452, header.getInt());
    assertEquals(1600, header.getInt());
    assertEquals(900, header.getInt());
    assertEquals(8, header.get());
    assertEquals(2, header.get());

    // The first IDAT starts at 33 with the zlib header 78 da.
    assertEquals(IDAT, ByteBuffer.wrap(file, 37, 4).getInt());
    assertEquals(0x78, file[41] & 0xFF);
    assertEquals(0xda, file[42] & 0xFF);
  }

  @Test
  void twoWritesOfOneImageAreTheSameBytes() {
    assertArrayEquals(Png.encode(gradient()), Png.encode(gradient()));
  }

  @Test
  void aLargeImageIsSplitIntoChunksOf65536BytesButTheLast() {
    byte[] rows = new byte[Pose.HEIGHT * ROW];
    new SplittableRandom(7).nextBytes(rows);

    for (int y = 0; y < Pose.HEIGHT; y++) {
      rows[y * ROW] = 0;
    }

    byte[] file = Png.encode(rows);

    assertInstanceOf(Reading.Accepted.class, PngFile.read(file));

    // Random bytes do not compress, so the stream is longer than one chunk. Each chunk but the last
    // holds 65,536 bytes and the last from 1 to 65,536.
    int at = 33;
    var sizes = new ArrayList<Integer>();
    while (ByteBuffer.wrap(file, at + 4, 4).getInt() == IDAT) {
      int size = ByteBuffer.wrap(file, at, 4).getInt();
      sizes.add(size);
      at += 12 + size;
    }

    assertTrue(sizes.size() > 1);
    sizes.subList(0, sizes.size() - 1).forEach(size -> assertEquals(Png.IDAT_SIZE, size));
    assertTrue(sizes.getLast() >= 1 && sizes.getLast() <= Png.IDAT_SIZE);
  }

  /// The reason the refusal gives for the image rule each fixture directory that breaks one breaks.
  private static final Map<String, String> BROKEN_REASONS =
      Map.of(
          "png-chunk", "the chunks are not IHDR, one or more IDAT and IEND",
          "png-dimensions", "IHDR is not 1600 by 900, 8 bits, color type 2, no interlace",
          "png-idat-size", "an IDAT chunk holds 8192 bytes",
          "png-zlib", "the zlib header is not 78 da",
          "png-filter", "row 0 has a filter type other than 0");

  @Test
  void everyImageOfTheFixturesIsReadAsItsCaseSays() throws IOException {
    List<Path> images;
    try (Stream<Path> walk = Files.walk(RenderFixtures.RENDERS.resolve("directories"))) {
      images = walk.filter(file -> file.toString().endsWith(".png")).sorted().toList();
    }

    for (Path image : images) {
      String directory = image.getParent().getParent().getFileName().toString();
      Reading<byte[]> reading = PngFile.read(Files.readAllBytes(image));

      if (BROKEN_REASONS.containsKey(directory)) {
        var broken = assertInstanceOf(Reading.Refused.class, reading, image.toString());
        assertEquals(Cause.INCONSISTENT, broken.refusal().cause(), image.toString());
        assertEquals(BROKEN_REASONS.get(directory), broken.refusal().reason(), image.toString());
      } else {
        assertInstanceOf(Reading.Accepted.class, reading, image.toString());
      }
    }

    assertFalse(images.isEmpty());
  }

  @Test
  void aTruncatedOrAlteredFileIsRefusedAtTheChunkRule() throws IOException {
    byte[] file =
        Files.readAllBytes(
            RenderFixtures.RENDERS.resolve("directories/one-box/renders/top.after.png"));
    byte[] cut = Arrays.copyOf(file, file.length - 5);
    byte[] flipped = file.clone();
    flipped[60] ^= 1;
    byte[] trailing = Arrays.copyOf(file, file.length + 1);

    for (byte[] broken : List.of(cut, flipped, trailing, new byte[0])) {
      var reading = assertInstanceOf(Reading.Refused.class, PngFile.read(broken));
      assertEquals(Cause.INCONSISTENT, reading.refusal().cause());
    }
  }

  private static String reasonOf(byte[] file) {
    return assertInstanceOf(Reading.Refused.class, PngFile.read(file)).refusal().reason();
  }

  @Test
  void namesTheChunkRuleAFileBreaks() throws IOException {
    byte[] file =
        Files.readAllBytes(
            RenderFixtures.RENDERS.resolve("directories/one-box/renders/top.after.png"));
    byte[] cut = Arrays.copyOf(file, file.length - 5);
    byte[] trailing = Arrays.copyOf(file, file.length + 1);
    byte[] longerThanTheFile = file.clone();
    longerThanTheFile[Png.SIGNATURE_SIZE] = 0x7f;
    // A length with its top bit set is more than the file holds, not a negative count.
    byte[] topBitLength = file.clone();
    topBitLength[Png.SIGNATURE_SIZE] = (byte) 0x80;
    byte[] flipped = file.clone();
    flipped[60] ^= 1;

    assertEquals("the file ends inside a chunk", reasonOf(cut));
    assertEquals("the file ends inside a chunk", reasonOf(trailing));
    assertEquals("the file ends inside a chunk", reasonOf(longerThanTheFile));
    assertEquals("the file ends inside a chunk", reasonOf(topBitLength));
    assertEquals("the CRC of a IDAT chunk is wrong", reasonOf(flipped));
  }

  @Test
  void aFileWithAnyByteOfTheSignatureAlteredIsRefusedAtTheChunkRule() throws IOException {
    byte[] file =
        Files.readAllBytes(
            RenderFixtures.RENDERS.resolve("directories/one-box/renders/top.after.png"));

    for (int at = 0; at < 8; at++) {
      byte[] altered = file.clone();
      altered[at] ^= 1;

      var reading = assertInstanceOf(Reading.Refused.class, PngFile.read(altered));
      assertEquals(Cause.INCONSISTENT, reading.refusal().cause(), "signature byte " + at);
      assertEquals(
          "the file does not start with the PNG signature",
          reading.refusal().reason(),
          "signature byte " + at);
    }
  }
}
