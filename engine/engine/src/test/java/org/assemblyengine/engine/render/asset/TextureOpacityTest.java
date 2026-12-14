package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/// Pins when a texture hides what its faces cover in a scene tile: every pixel of its first frame
/// has an alpha of at least 128, read in each form of PNG, and a file the build does not read is
/// opaque.
class TextureOpacityTest {
  private static boolean opaque(TestPng png) {
    return TexturePng.opaque(png.build());
  }

  @Test
  void anAlphaOf128IsOpaqueAndOneOf127IsNot() {
    assertTrue(opaque(TestPng.rgba(2, 1, 0xFF000000, 0x80000000)));
    assertFalse(opaque(TestPng.rgba(2, 1, 0xFF000000, 0x7F000000)));
    // The clear pixel is the last one, so a reader that stops early misses it.
    assertFalse(opaque(TestPng.rgba(2, 2, 0xFF000000, 0xFF000000, 0xFF000000, 0x00000000)));
  }

  @Test
  void grayWithAlphaReadsItsAlphaAndSixteenBitsTheHighByte() {
    assertTrue(opaque(new TestPng(1, 1, 8, 4).rows(new byte[][] {{0, (byte) 128}})));
    assertFalse(opaque(new TestPng(1, 1, 8, 4).rows(new byte[][] {{(byte) 255, 127}})));
    // Alpha 0x7FFF is 127 by its high byte and 255 by its low one, and 0x8000 the other way.
    assertFalse(opaque(new TestPng(1, 1, 16, 4).rows(new byte[][] {{0, 0, 0x7F, (byte) 0xFF}})));
    assertTrue(opaque(new TestPng(1, 1, 16, 4).rows(new byte[][] {{0, 0, (byte) 0x80, 0}})));
    assertFalse(
        opaque(
            new TestPng(1, 1, 16, 6).rows(new byte[][] {{0, 0, 0, 0, 0, 0, 0x7F, (byte) 0xFF}})));
  }

  @Test
  void aPaletteIndexTakesItsTransparencyEntryOr255PastTheChunk() {
    byte[] palette = TestPng.bytes(255, 0, 0, 0, 255, 0, 0, 0, 255);
    // Indices 0, 1 and 2 at 2 bits.
    byte[][] rows = {{0b00_01_10_00}};

    assertFalse(
        opaque(
            new TestPng(3, 1, 2, 3)
                .rows(rows)
                .chunk("PLTE", palette)
                .chunk("tRNS", TestPng.bytes(255, 127))));
    // The chunk is shorter than the palette: index 2 is past it and opaque.
    assertTrue(
        opaque(
            new TestPng(3, 1, 2, 3)
                .rows(rows)
                .chunk("PLTE", palette)
                .chunk("tRNS", TestPng.bytes(255, 128))));
  }

  @Test
  void aPaletteIndexWithNoPaletteEntryIsOpaqueThoughARenderDrawsItClear() {
    byte[] file =
        new TestPng(1, 1, 8, 3)
            .rows(new byte[][] {{3}})
            .chunk("PLTE", TestPng.bytes(9, 9, 9))
            .build();

    assertTrue(TexturePng.opaque(file));
    assertTrue(TexturePng.read(file).isPresent());
  }

  @Test
  void grayAndColorAreClearWhereTheirTransparencyColorIs() {
    assertFalse(
        opaque(
            new TestPng(2, 1, 8, 0)
                .rows(new byte[][] {{10, 20}})
                .chunk("tRNS", TestPng.bytes(0, 20))));
    assertTrue(
        opaque(
            new TestPng(2, 1, 8, 0)
                .rows(new byte[][] {{10, 20}})
                .chunk("tRNS", TestPng.bytes(0, 30))));
    // A one-bit gray of 0 keyed by 0.
    assertFalse(
        opaque(
            new TestPng(2, 1, 1, 0)
                .rows(new byte[][] {{(byte) 0b10_000000}})
                .chunk("tRNS", TestPng.bytes(0, 0))));

    byte[][] color = {{1, 2, 3, 4, 5, 6}};
    assertFalse(
        opaque(new TestPng(2, 1, 8, 2).rows(color).chunk("tRNS", TestPng.bytes(0, 4, 0, 5, 0, 6))));
    assertTrue(
        opaque(new TestPng(2, 1, 8, 2).rows(color).chunk("tRNS", TestPng.bytes(0, 4, 0, 5, 0, 7))));
    // At 16 bits the key holds the whole sample, so a key that matches the high bytes only misses.
    assertTrue(
        opaque(
            new TestPng(1, 1, 16, 2)
                .rows(new byte[][] {{4, 1, 5, 1, 6, 1}})
                .chunk("tRNS", TestPng.bytes(4, 0, 5, 0, 6, 0))));
  }

  @Test
  void aPngWithNoAlphaAndNoTransparencyIsOpaque() {
    assertTrue(opaque(new TestPng(2, 1, 8, 2).rows(new byte[][] {{0, 0, 0, 0, 0, 0}})));
    assertTrue(opaque(new TestPng(2, 1, 8, 0).rows(new byte[][] {{0, 0}})));
  }

  @Test
  void onlyTheFirstFrameIsRead() {
    // Two wide and four tall: the second frame's pixels are clear.
    int solid = 0xFF101010;
    assertTrue(opaque(TestPng.rgba(2, 4, solid, solid, solid, solid, 0, 0, 0, 0)));
    assertFalse(opaque(TestPng.rgba(2, 4, solid, solid, solid, 0, 0, 0, 0, 0)));
  }

  @Test
  void aFileTheBuildDoesNotReadIsOpaque() {
    byte[] clear = TestPng.rgba(1, 1, 0).build();
    byte[] cut = Arrays.copyOf(clear, clear.length - 20);

    assertTrue(opaque(TestPng.rgba(1, 1, 0).interlace(1)));
    assertTrue(TexturePng.opaque(cut));
    assertTrue(TexturePng.opaque(new byte[] {1, 2, 3}));
  }
}
