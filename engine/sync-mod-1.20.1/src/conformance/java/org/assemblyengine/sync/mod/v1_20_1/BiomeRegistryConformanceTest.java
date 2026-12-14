package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.FoliageColor;
import net.minecraft.world.level.GrassColor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Holds the biomes of the registry to the game and to the fixtures of
/// `engine/conformance/fixtures/streamed-fetch`: the entry of each `minecraft:` biome of the
/// `registry` case is the entry the game's own biome gives, the colors of `registry-wide-colors`
/// are the low 24 bits of what the game holds, and the position of every `minecraft:` biome in the
/// colormaps is the one the game's own lookup computes, so arithmetic in floats is found out.
class BiomeRegistryConformanceTest {
  private static final Path FIXTURES = Path.of("..", "conformance", "fixtures", "streamed-fetch");
  private static final int COLORMAP_PIXELS = 256 * 256;
  private static HolderLookup<Biome> vanilla;

  @BeforeAll
  static void bootstrapTheGame() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
    vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
  }

  private static Registry fixture(String name) throws IOException {
    byte[] body = Files.readAllBytes(FIXTURES.resolve(name).resolve("response.json"));
    Parsed<Registry> parsed = Registry.read(body);
    assertTrue(parsed instanceof Parsed.Accepted, name + " is a valid registry");
    return ((Parsed.Accepted<Registry>) parsed).value();
  }

  @TestFactory
  Stream<DynamicTest> everyMinecraftBiomeOfTheRegistryCaseIsTheEntryTheGameGives()
      throws IOException {
    Registry registry = fixture("registry");
    Map<String, Registry.Biome> dumped = BiomeDump.of(vanilla);

    return registry.biomes().entrySet().stream()
        .filter(biome -> biome.getKey().startsWith("minecraft:"))
        .map(biome ->
            dynamicTest(
                biome.getKey(), () -> assertEquals(biome.getValue(), dumped.get(biome.getKey()))));
  }

  @Test
  void theRegistryCaseHoldsTaigaWhereArithmeticInFloatsIsOneStepOff() throws IOException {
    Registry.Biome taiga = fixture("registry").biomes().get("minecraft:taiga");

    assertEquals(new Registry.Colormap(191, 203), taiga.colormap());
  }

  @Test
  void aColorTheGameHoldsOutsideTwentyFourBitsIsWrittenAsItsLowBits() throws IOException {
    String held =
        Files.readString(
            FIXTURES.resolve("registry-wide-colors").resolve("game.json"), StandardCharsets.UTF_8);
    JsonObject colors =
        JsonParser.parseString(held)
            .getAsJsonObject()
            .getAsJsonObject("biomes")
            .getAsJsonObject("example:neon");
    BiomeSpecialEffects effects =
        new BiomeSpecialEffects.Builder()
            .waterColor(colors.get("water_color").getAsInt())
            .waterFogColor(329011)
            .fogColor(12638463)
            .skyColor(7907327)
            .grassColorOverride(colors.get("grass_color").getAsInt())
            .foliageColorOverride(colors.get("foliage_color").getAsInt())
            .build();
    // Temperature 0.8 and downfall 0.4, the plains', put the biome at 50 and 173.
    Biome biome =
        new Biome.BiomeBuilder()
            .hasPrecipitation(true)
            .temperature(0.8F)
            .downfall(0.4F)
            .specialEffects(effects)
            .mobSpawnSettings(MobSpawnSettings.EMPTY)
            .generationSettings(BiomeGenerationSettings.EMPTY)
            .build();

    Registry.Biome entry = BiomeDump.entryOf(biome);

    assertEquals(fixture("registry-wide-colors").biomes().get("example:neon"), entry);
  }

  /// The game's own lookup, read through a colormap whose pixel k holds k, gives `y * 256 + x`.
  @TestFactory
  Stream<DynamicTest> everyMinecraftBiomeIsAtThePositionTheGamesOwnLookupComputes() {
    var identity = new int[COLORMAP_PIXELS];
    for (int pixel = 0; pixel < identity.length; pixel++) {
      identity[pixel] = pixel;
    }
    GrassColor.init(identity);
    FoliageColor.init(identity);

    return vanilla
        .listElements()
        .filter(holder -> holder.key().location().getNamespace().equals("minecraft"))
        .map(holder ->
            dynamicTest(
                holder.key().location().toString(),
                () -> {
                  Biome biome = holder.value();
                  Registry.Colormap position = BiomeDump.entryOf(biome).colormap();

                  int expected = position.y() * 256 + position.x();
                  assertEquals(expected, grassFromTexture(biome), "grass");
                  assertEquals(expected, foliageFromTexture(biome), "foliage");
                }));
  }

  private static int grassFromTexture(Biome biome) throws ReflectiveOperationException {
    return fromTexture(biome, "getGrassColorFromTexture");
  }

  private static int foliageFromTexture(Biome biome) throws ReflectiveOperationException {
    return fromTexture(biome, "getFoliageColorFromTexture");
  }

  /// The game's lookup in the colormap for a biome, whether or not the biome overrides the color or
  /// has a modifier, which only the private method skips.
  private static int fromTexture(Biome biome, String name) throws ReflectiveOperationException {
    Method method = Biome.class.getDeclaredMethod(name);
    method.setAccessible(true);
    return (int) method.invoke(biome);
  }

  @Test
  void aBiomeWithNoOverrideAndTheNoneModifierIsReadByThePublicLookupToo() {
    var identity = new int[COLORMAP_PIXELS];
    for (int pixel = 0; pixel < identity.length; pixel++) {
      identity[pixel] = pixel;
    }
    GrassColor.init(identity);
    FoliageColor.init(identity);
    Biome plains =
        vanilla
            .listElements()
            .filter(holder -> holder.key().location().toString().equals("minecraft:plains"))
            .findFirst()
            .orElseThrow()
            .value();
    Registry.Colormap position = BiomeDump.entryOf(plains).colormap();

    assertEquals(position.y() * 256 + position.x(), plains.getGrassColor(0, 0));
    assertEquals(position.y() * 256 + position.x(), plains.getFoliageColor());
  }
}
