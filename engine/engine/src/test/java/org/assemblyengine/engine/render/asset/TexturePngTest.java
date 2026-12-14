package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Optional;
import org.assemblyengine.engine.render.raster.RasterProbe;
import org.assemblyengine.engine.render.raster.Texture;
import org.junit.jupiter.api.Test;

/// Pins how a texture entry of the asset archive is read into pixels: every color type and bit
/// depth, each filter, the `tRNS` chunk, a strip of frames, and the files that give nothing, so
/// that a face shows the missing texture.
class TexturePngTest {
  private static final int RED = 0xFFFF0000;
  private static final int GREEN = 0xFF00FF00;
  private static final int BLUE = 0xFF0000FF;
  private static final int CLEAR = 0x00123456;

  // The pixels of a texture row by row, read back by sampling the middle of each.
  private static int[] pixels(Texture texture) {
    int width = RasterProbe.width(texture);
    int height = RasterProbe.height(texture);
    var pixels = new int[width * height];

    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        pixels[y * width + x] = RasterProbe.sample(texture, (x + 0.5) / width, (y + 0.5) / height);
      }
    }

    return pixels;
  }

  private static Texture read(byte[] file) {
    return TexturePng.read(file).orElseThrow();
  }

  /// Builds a PNG with the given `IHDR` chunks and a readable pixel.
  private static byte[] textureFile(byte[]... headers) {
    var file = new ByteArrayOutputStream();
    file.writeBytes(RasterProbe.signature());

    for (byte[] header : headers) {
      TestPng.chunk(file, "IHDR", header);
    }

    TestPng.chunk(file, "IDAT", TestPng.rgba(1, 1, RED).compressed());
    TestPng.chunk(file, "IEND", new byte[0]);

    return file.toByteArray();
  }

  @Test
  void anRgbaFileGivesItsPixelsWithTheirAlpha() {
    Texture texture = read(TestPng.rgba(2, 2, RED, GREEN, BLUE, CLEAR).build());

    assertEquals(2, RasterProbe.width(texture));
    assertEquals(2, RasterProbe.height(texture));
    assertEquals(
        Arrays.toString(new int[] {RED, GREEN, BLUE, CLEAR}), Arrays.toString(pixels(texture)));
  }

  @Test
  void everyFilterTypeGivesTheSamePixelsAsNoFilter() {
    int[] argb = new int[16];
    for (int i = 0; i < argb.length; i++) {
      argb[i] = 0xFF000000 | (i * 37 % 256) << 16 | (i * 91 % 256) << 8 | (i * 143 % 256);
    }

    String plain = Arrays.toString(pixels(read(TestPng.rgba(4, 4, argb).build())));

    for (int filter = 1; filter <= 4; filter++) {
      byte[] file = TestPng.rgba(4, 4, argb).filters(filter).build();

      assertEquals(plain, Arrays.toString(pixels(read(file))), "filter " + filter);
    }

    // A different filter on each row, as encoders that pick the best one write.
    byte[] mixed = TestPng.rgba(4, 4, argb).filters(1, 2, 3, 4).build();

    assertEquals(plain, Arrays.toString(pixels(read(mixed))), "mixed");
  }

  @Test
  void paethTakesTheAboveWhenItIsAsNearAsTheAboveLeft() {
    // The second pixel of the second row has 0 at its left, 3 above and 1 above and to the left.
    // The estimate is 2, which is 1 from the above and 1 from the above left, and the format
    // names the above in a tie between those two.
    byte[][] rows = {{1, 3}, {0, 5}};
    byte[] file = new TestPng(2, 2, 8, 0).rows(rows).filters(4).build();

    assertEquals(
        Arrays.toString(new int[] {0xFF010101, 0xFF030303, 0xFF000000, 0xFF050505}),
        Arrays.toString(pixels(read(file))));
  }

  @Test
  void anRgbFileIsOpaqueUnlessTransparencyNamesItsColor() {
    byte[][] rows = {{(byte) 255, 0, 0, 0, (byte) 255, 0}};
    byte[] opaque = new TestPng(2, 1, 8, 2).rows(rows).build();
    byte[] keyed =
        new TestPng(2, 1, 8, 2).rows(rows).chunk("tRNS", TestPng.bytes(0, 0, 0, 255, 0, 0)).build();

    assertEquals(Arrays.toString(new int[] {RED, GREEN}), Arrays.toString(pixels(read(opaque))));
    // The key names the green pixel, which keeps its color and loses its alpha.
    assertEquals(
        Arrays.toString(new int[] {RED, 0x0000FF00}), Arrays.toString(pixels(read(keyed))));
  }

  @Test
  void aPaletteFileGivesTheEntryOfEachIndexWithTheAlphaTransparencyGives() {
    // Four indices of 2 bits in one byte: 0, 1, 2, 3.
    byte[][] rows = {{0b00_01_10_11}};
    byte[] file =
        new TestPng(4, 1, 2, 3)
            .rows(rows)
            .chunk("PLTE", TestPng.bytes(255, 0, 0, 0, 255, 0, 0, 0, 255, 9, 9, 9))
            .chunk("tRNS", TestPng.bytes(255, 128))
            .build();

    // The last index has no alpha entry, so it is opaque; the second is half clear.
    assertEquals(
        Arrays.toString(new int[] {RED, 0x8000FF00, BLUE, 0xFF090909}),
        Arrays.toString(pixels(read(file))));
  }

  @Test
  void aPaletteIndexWithNoEntryIsClear() {
    byte[][] rows = {{3}};
    byte[] file =
        new TestPng(1, 1, 8, 3).rows(rows).chunk("PLTE", TestPng.bytes(255, 0, 0)).build();

    assertEquals(0, RasterProbe.sample(read(file), 0.5, 0.5));
  }

  @Test
  void grayFilesAreScaledToEightBitsAtEachDepth() {
    // One-bit gray: 1 then 0 in the first two bits.
    byte[] one = new TestPng(2, 1, 1, 0).rows(new byte[][] {{(byte) 0b10_000000}}).build();
    // Four-bit gray: 0xF then 0x5.
    byte[] four = new TestPng(2, 1, 4, 0).rows(new byte[][] {{(byte) 0xF5}}).build();
    byte[] eight = new TestPng(1, 1, 8, 0).rows(new byte[][] {{(byte) 0x40}}).build();
    // Sixteen-bit gray 0x8000 is 0x7F after scaling 255 over 65535, rounded down.
    byte[] sixteen = new TestPng(1, 1, 16, 0).rows(new byte[][] {{(byte) 0x80, 0}}).build();

    assertEquals(
        Arrays.toString(new int[] {0xFFFFFFFF, 0xFF000000}), Arrays.toString(pixels(read(one))));
    assertEquals(
        Arrays.toString(new int[] {0xFFFFFFFF, 0xFF555555}), Arrays.toString(pixels(read(four))));
    assertEquals(0xFF404040, RasterProbe.sample(read(eight), 0, 0));
    assertEquals(0xFF7F7F7F, RasterProbe.sample(read(sixteen), 0, 0));
  }

  @Test
  void aGrayFileWithAKeyIsClearAtThatValue() {
    byte[] file =
        new TestPng(2, 1, 8, 0)
            .rows(new byte[][] {{10, 20}})
            .chunk("tRNS", TestPng.bytes(0, 20))
            .build();

    assertEquals(
        Arrays.toString(new int[] {0xFF0A0A0A, 0x00141414}), Arrays.toString(pixels(read(file))));
  }

  @Test
  void grayWithAlphaGivesTheAlphaItStores() {
    byte[] file = new TestPng(1, 1, 8, 4).rows(new byte[][] {{50, 100}}).build();

    assertEquals(0x64323232, RasterProbe.sample(read(file), 0, 0));
  }

  @Test
  void sixteenBitSamplesAreCutToTheirHighByte() {
    byte[][] rows = {{(byte) 0xAB, (byte) 0xFF, (byte) 0xCD, 0, (byte) 0xEF, 0, (byte) 0x12, 0}};
    byte[] file = new TestPng(1, 1, 16, 6).rows(rows).build();

    // Red 0xABFF, green 0xCD00, blue 0xEF00 and alpha 0x1200.
    assertEquals(0x12ABCDEF, RasterProbe.sample(read(file), 0, 0));
  }

  @Test
  void aStripOfFramesGivesItsFirstFrame() {
    // Two wide and six tall is three frames of 2 by 2: the first has the red and green pixels.
    int[] strip = {RED, GREEN, RED, GREEN, BLUE, BLUE, BLUE, BLUE, BLUE, BLUE, BLUE, BLUE};
    Texture texture = read(TestPng.rgba(2, 6, strip).build());

    assertEquals(2, RasterProbe.height(texture));
    assertEquals(
        Arrays.toString(new int[] {RED, GREEN, RED, GREEN}), Arrays.toString(pixels(texture)));
  }

  @Test
  void aPositionOffTheTextureTakesThePixelOnItsEdge() {
    Texture texture = read(TestPng.rgba(2, 2, RED, GREEN, BLUE, CLEAR).build());

    assertEquals(RED, RasterProbe.sample(texture, -5, -5));
    assertEquals(CLEAR, RasterProbe.sample(texture, 5, 5));
    assertEquals(GREEN, RasterProbe.sample(texture, 1, 0));
    assertEquals(BLUE, RasterProbe.sample(texture, 0.49, 0.5));
  }

  @Test
  void aFileThatIsNotAReadablePngGivesNothing() {
    byte[] good = TestPng.rgba(2, 2, RED, GREEN, BLUE, CLEAR).build();
    var notPng = good.clone();
    notPng[1] = 'X';

    assertTrue(TexturePng.read(new byte[] {1}).isEmpty(), "not a PNG");
    assertTrue(TexturePng.read(notPng).isEmpty(), "bad signature");
    assertTrue(TexturePng.read(Arrays.copyOf(good, good.length - 20)).isEmpty(), "cut short");
    assertTrue(TexturePng.read(Arrays.copyOf(good, good.length - 12)).isEmpty(), "no IEND chunk");
  }

  @Test
  void aWrongCrcOrBytesAfterIendDoNotStopAFileFromBeingRead() {
    byte[] good = TestPng.rgba(1, 1, RED).build();
    var wrongCrc = good.clone();
    // The last byte of the CRC of IHDR, the chunk after the signature.
    wrongCrc[8 + 25 - 1] ^= (byte) 0xFF;

    assertEquals(RED, RasterProbe.sample(read(wrongCrc), 0, 0), "wrong CRC");
    assertEquals(RED, RasterProbe.sample(read(Arrays.copyOf(good, good.length + 5)), 0, 0));
  }

  @Test
  void bytesThatAreNoChunkBeforeIendGiveNothing() {
    byte[] good = TestPng.rgba(1, 1, RED).build();
    // The IEND chunk is 12 bytes; five bytes of it are less than a chunk.
    byte[] cutInIend = Arrays.copyOf(good, good.length - 7);

    assertTrue(TexturePng.read(cutInIend).isEmpty());
  }

  @Test
  void aChunkLengthWithItsTopBitSetGivesNothing() {
    byte[] topBitLength = TestPng.rgba(1, 1, RED).build();
    // The length of IHDR, the chunk after the signature, is more than the file holds.
    topBitLength[8] = (byte) 0x80;

    assertTrue(TexturePng.read(topBitLength).isEmpty());
  }

  @Test
  void aFileWithAnyByteOfTheSignatureAlteredGivesNothing() {
    byte[] good = TestPng.rgba(2, 2, RED, GREEN, BLUE, CLEAR).build();

    for (int at = 0; at < 8; at++) {
      var altered = good.clone();
      altered[at] ^= 1;

      assertTrue(TexturePng.read(altered).isEmpty(), "signature byte " + at);
    }
  }

  @Test
  void aHeaderThisDoesNotReadGivesNothing() {
    byte[][] rows = {{0, 0, 0, 0}};
    // Adam7 interlacing, an impossible depth for the type, an unknown type and a zero width.
    assertTrue(TexturePng.read(new TestPng(1, 1, 8, 6).rows(rows).interlace(1).build()).isEmpty());
    assertTrue(TexturePng.read(new TestPng(1, 1, 4, 6).rows(rows).build()).isEmpty());
    assertTrue(TexturePng.read(new TestPng(1, 1, 8, 5).rows(rows).build()).isEmpty());
    assertTrue(TexturePng.read(new TestPng(0, 1, 8, 6).rows(rows).build()).isEmpty());
  }

  @Test
  void aHeaderMustBePresentAndUniqueAndItsFirstOccurrenceMustBeValid() {
    byte[] valid = TestPng.bytes(0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0);
    byte[] invalid = TestPng.bytes(0, 0, 0, 0, 0, 0, 0, 1, 8, 6, 0, 0, 0);

    assertEquals(RED, RasterProbe.sample(read(textureFile(valid)), 0, 0), "valid control");
    assertTrue(TexturePng.read(textureFile()).isEmpty(), "missing IHDR");
    assertTrue(TexturePng.read(textureFile(valid, valid)).isEmpty(), "duplicate IHDR");
    assertTrue(TexturePng.read(textureFile(invalid, valid)).isEmpty(), "invalid first IHDR");
  }

  @Test
  void dataThatIsCorruptOrTooShortOrFiltersByAnUnknownTypeGivesNothing() {
    byte[][] rows = {{1, 2, 3, 4}};
    byte[] good = TestPng.rgba(1, 1, RED).build();
    // A byte flipped inside the zlib stream breaks its header.
    var corrupt = good.clone();
    corrupt[8 + 25 + 8] ^= (byte) 0xFF;

    assertTrue(TexturePng.read(corrupt).isEmpty(), "corrupt");

    byte[][] oneRow = {{1, 2, 3, 4, 5, 6, 7, 8}};

    assertTrue(
        TexturePng.read(new TestPng(2, 2, 8, 6).rows(oneRow).build()).isEmpty(), "one row of two");
    assertTrue(
        TexturePng.read(new TestPng(1, 1, 8, 6).rows(rows).filters(5).build()).isEmpty(),
        "filter 5");
  }

  @Test
  void aFrameLargerThanTheLimitGivesNothingWithoutAllocatingIt() {
    // 2049 by 2049 is just past 4,194,304 pixels; the data is not even present.
    var file = new ByteArrayOutputStream();
    file.writeBytes(RasterProbe.signature());
    byte[] header = {0, 0, 8, 1, 0, 0, 8, 1, 8, 6, 0, 0, 0};
    TestPng.chunk(file, "IHDR", header);
    TestPng.chunk(file, "IEND", new byte[0]);

    Optional<Texture> texture = TexturePng.read(file.toByteArray());

    assertTrue(texture.isEmpty());
  }
}
