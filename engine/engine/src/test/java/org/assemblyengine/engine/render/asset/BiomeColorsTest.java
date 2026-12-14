package org.assemblyengine.engine.render.asset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.render.raster.CellBiomes;
import org.assemblyengine.engine.render.raster.Looks;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;

/// Pins how a cell's biome, a registry dump's entries and the archive's colormaps give the tint of
/// a block.
class BiomeColorsTest {
  private static final int SIZE = 256;
  private static final String GRASS_MAP = "assets/minecraft/textures/colormap/grass.png";
  private static final String FOLIAGE_MAP = "assets/minecraft/textures/colormap/foliage.png";

  private static Content block(String block, String... properties) {
    var map = new LinkedHashMap<String, String>();
    for (int i = 0; i < properties.length; i += 2) {
      map.put(properties[i], properties[i + 1]);
    }

    return new Content.Plain(block, map);
  }

  private static CellBiomes in(String own) {
    return new CellBiomes(Optional.of(own), Optional.empty());
  }

  private static BiomeColors.Entry entry(int x, int y, int water, String modifier) {
    return new BiomeColors.Entry(x, y, water, modifier, OptionalInt.empty(), OptionalInt.empty());
  }

  /// A colormap of `size` by `width` pixels whose pixel at (x, y) is `0xFF000000` with the red `x`,
  /// the green `y` and the blue 0x55, so that a transposed read shows.
  private static byte[] colormap(int width, int height) {
    var argb = new int[width * height];
    for (int y = 0; y < height; y++) {
      for (int x = 0; x < width; x++) {
        argb[y * width + x] = 0xFF000000 | (x & 0xFF) << 16 | (y & 0xFF) << 8 | 0x55;
      }
    }

    return TestPng.rgba(width, height, argb).build();
  }

  private static Map<String, byte[]> archive() {
    return Map.of(GRASS_MAP, colormap(SIZE, SIZE), FOLIAGE_MAP, colormap(SIZE, SIZE));
  }

  private static BiomeColors colors(Map<String, byte[]> archive) {
    return BiomeColors.of(
        Map.of(
            "x:meadow", entry(10, 20, 0x112233, "none"),
            "x:dark", entry(10, 20, 0x112233, "dark_forest"),
            "x:bog", entry(10, 20, 0x112233, "swamp"),
            "x:odd", entry(10, 20, 0x112233, "sideways"),
            "x:zero", entry(0, 0, 0, "none")),
        archive);
  }

  private static int grass(BiomeColors colors, String biome) {
    return colors.tint(block("minecraft:grass_block"), in(biome)).grass();
  }

  @Test
  void aColormapPixelIsReadAtItsColumnAndRow() {
    BiomeColors colors = colors(archive());

    assertEquals(0x0A1455, grass(colors, "x:meadow"));
    assertEquals(0x0A1455, colors.tint(block("minecraft:oak_leaves"), in("x:meadow")).foliage());
  }

  @Test
  void theDarkForestHalvesTheSumOfTheMaskedColorAndTheDarkGreen() {
    int expected = ((0x0A1455 & 0xFEFEFE) + 0x28340A) >> 1;

    assertEquals(expected, grass(colors(archive()), "x:dark"));
  }

  @Test
  void theSwampIsItsOwnGreenWhateverTheColormapHolds() {
    assertEquals(0x6A7039, grass(colors(archive()), "x:bog"));
  }

  @Test
  void aModifierThatIsNotKnownChangesNothing() {
    assertEquals(0x0A1455, grass(colors(archive()), "x:odd"));
  }

  @Test
  void aBiomeOfItsOwnGrassColorSkipsTheColormapButNotItsModifier() {
    var entries =
        Map.of(
            "x:own",
            new BiomeColors.Entry(
                10, 20, 0, "none", OptionalInt.of(0x102030), OptionalInt.of(0x405060)),
            "x:ownDark",
            new BiomeColors.Entry(
                10, 20, 0, "dark_forest", OptionalInt.of(0x102030), OptionalInt.empty()));
    BiomeColors colors = BiomeColors.of(entries, archive());

    assertEquals(0x102030, grass(colors, "x:own"));
    assertEquals(0x405060, colors.tint(block("minecraft:oak_leaves"), in("x:own")).foliage());
    assertEquals(((0x102030 & 0xFEFEFE) + 0x28340A) >> 1, grass(colors, "x:ownDark"));
  }

  @Test
  void waterTakesTheEntryColorEvenWhenTheArchiveHasNoColormap() {
    BiomeColors colors = colors(Map.of());

    assertEquals(0x112233, colors.tint(block("minecraft:water"), in("x:meadow")).water());
    assertEquals(0, colors.tint(block("minecraft:water"), in("x:zero")).water());
  }

  @Test
  void aColormapThatIsAbsentOrNotExactlySquareGivesThePlainsForThatKindOnly() {
    var archive = new LinkedHashMap<String, byte[]>();
    archive.put(GRASS_MAP, colormap(SIZE, SIZE + 1));
    archive.put(FOLIAGE_MAP, colormap(SIZE, SIZE));
    BiomeColors colors = colors(archive);

    assertEquals(0x91BD59, grass(colors, "x:meadow"));
    assertEquals(0x91BD59, grass(colors, "x:dark"));
    assertEquals(0x0A1455, colors.tint(block("minecraft:oak_leaves"), in("x:meadow")).foliage());

    archive.put(GRASS_MAP, colormap(SIZE - 1, SIZE - 1));
    assertEquals(0x91BD59, grass(colors(archive), "x:meadow"));

    archive.put(GRASS_MAP, new byte[] {1, 2, 3});
    assertEquals(0x91BD59, grass(colors(archive), "x:meadow"));
  }

  @Test
  void aBiomeTheDumpDoesNotListOrACellWithNoBiomeIsInThePlains() {
    BiomeColors colors = colors(archive());

    assertEquals(0x91BD59, grass(colors, "x:unlisted"));
    assertEquals(0x91BD59, colors.tint(block("minecraft:grass_block"), CellBiomes.NONE).grass());
    assertEquals(0x77AB2F, colors.tint(block("minecraft:oak_leaves"), CellBiomes.NONE).foliage());
    assertEquals(0x3F76E4, colors.tint(block("minecraft:water"), CellBiomes.NONE).water());
  }

  @Test
  void fallbackColorsKeepTheirCachesSeparate() {
    BiomeColors first = BiomeColors.plains();
    BiomeColors second = BiomeColors.plains();
    BiomeColors empty = BiomeColors.of(Map.of(), Map.of());

    assertNotSame(first, second);
    assertNotSame(first, empty);
    assertNotSame(second, empty);
    for (String name :
        List.of("minecraft:grass_block", "minecraft:oak_leaves", "minecraft:water")) {
      Tint expected = first.tint(block(name), CellBiomes.NONE);
      assertEquals(expected, second.tint(block(name), CellBiomes.NONE));
      assertEquals(expected, empty.tint(block(name), CellBiomes.NONE));
    }
  }

  @Test
  void aTintHoldsTheColorOfItsOwnGroupOnly() {
    Tint grass = colors(archive()).tint(block("minecraft:grass_block"), in("x:meadow"));

    assertEquals(-1, grass.foliage());
    assertEquals(-1, grass.water());
    assertEquals(Tint.NONE, colors(archive()).tint(block("minecraft:stone"), in("x:meadow")));
  }

  @Test
  void theUpperHalfOfATallPlantTakesTheGrassOfTheCellBelow() {
    BiomeColors colors = colors(archive());
    var cells = new CellBiomes(Optional.of("x:meadow"), Optional.of("x:bog"));

    assertEquals(
        0x6A7039, colors.tint(block("minecraft:tall_grass", "half", "upper"), cells).grass());
    assertEquals(
        0x6A7039, colors.tint(block("minecraft:large_fern", "half", "upper"), cells).grass());
    assertEquals(
        0x0A1455, colors.tint(block("minecraft:tall_grass", "half", "lower"), cells).grass());
    assertEquals(0x0A1455, colors.tint(block("minecraft:grass", "half", "upper"), cells).grass());
  }

  @Test
  void aCellNeedsItsBiomesOnlyWhenItsBlockTakesThemAndTheDumpHasEntries() {
    BiomeColors colors = colors(archive());

    assertEquals(Looks.Need.OWN, colors.need(block("minecraft:grass_block")));
    assertEquals(Looks.Need.OWN, colors.need(block("minecraft:water")));
    assertEquals(Looks.Need.OWN, colors.need(block("minecraft:tall_grass", "half", "lower")));
    assertEquals(
        Looks.Need.OWN_AND_BELOW, colors.need(block("minecraft:tall_grass", "half", "upper")));
    assertEquals(Looks.Need.NONE, colors.need(block("minecraft:stone")));
    assertEquals(Looks.Need.NONE, colors.need(block("minecraft:spruce_leaves")));
    assertEquals(Looks.Need.NONE, BiomeColors.plains().need(block("minecraft:grass_block")));
    assertEquals(
        Looks.Need.NONE, BiomeColors.of(Map.of(), archive()).need(block("minecraft:grass_block")));
  }

  @Test
  void theColorsOfAnEntryThatBreaksTheSchemaAreLeftOut() {
    String text =
        """
        {"biomes":{
          "x:ok":{"colormap":{"x":1,"y":2},"grass_modifier":"none","water_color":7},
          "x:off":{"colormap":{"x":256,"y":2},"grass_modifier":"none","water_color":7},
          "x:negative":{"colormap":{"x":1,"y":-1},"grass_modifier":"none","water_color":7},
          "x:bare":{"colormap":{"x":1,"y":2},"water_color":7}}}
        """;
    var read =
        assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)));
    Map<String, BiomeColors.Entry> entries = BiomeColors.entriesOf(read.value());

    assertEquals(Set.of("x:ok"), entries.keySet());
    assertTrue(entries.get("x:ok").grass().isEmpty());
    assertEquals(Map.of(), BiomeColors.entriesOf(JsonNull.NULL));
  }
}
