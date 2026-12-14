package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Lifecycle;
import java.util.OptionalInt;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import net.minecraft.world.level.biome.MobSpawnSettings;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins the dump of the biomes against the game's own: every biome of the server's registry is
/// listed, a data pack's among them, its colors are the low 24 bits the game draws, it names the
/// colors it sets itself and the modifier, and its place in the colormaps is worked out as the game
/// works it out, in doubles.
@ExtendWith(GameBootstrap.class)
class BiomeDumpTest {
  private static HolderLookup<Biome> vanilla;

  @BeforeAll
  static void biomesOfTheGame() {
    vanilla = TestBiomes.lookup();
  }

  private static Biome biome(float temperature, float downfall, BiomeSpecialEffects effects) {
    return new Biome.BiomeBuilder()
        .hasPrecipitation(true)
        .temperature(temperature)
        .downfall(downfall)
        .specialEffects(effects)
        .mobSpawnSettings(MobSpawnSettings.EMPTY)
        .generationSettings(BiomeGenerationSettings.EMPTY)
        .build();
  }

  private static BiomeSpecialEffects.Builder plainEffects() {
    return new BiomeSpecialEffects.Builder()
        .waterColor(4159204)
        .waterFogColor(329011)
        .fogColor(12638463)
        .skyColor(7907327);
  }

  /// A lookup holding the biomes given by id.
  private static HolderLookup<Biome> lookupOf(String id, Biome biome) {
    var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
    registry.register(
        ResourceKey.create(Registries.BIOME, new ResourceLocation(id)), biome, Lifecycle.stable());
    return registry.freeze().asLookup();
  }

  private static Registry.Biome entryOf(Biome biome) {
    return BiomeDump.of(lookupOf("example:test", biome)).get("example:test");
  }

  @Test
  void everyBiomeOfTheServersRegistryIsListedById() {
    var dumped = BiomeDump.of(vanilla);

    assertEquals(vanilla.listElements().count(), dumped.size());
    assertTrue(dumped.containsKey("minecraft:plains"));
    assertTrue(dumped.containsKey("minecraft:deep_dark"));
  }

  @Test
  void aBiomeOfADataPackIsListedLikeAnyOtherAndHoldsItsOwnColors() {
    Biome glade = biome(0.7F, 0.3F, plainEffects().waterColor(1193046).build());

    var dumped = BiomeDump.of(lookupOf("example:glade", glade));

    assertEquals(1, dumped.size());
    assertEquals(1193046, dumped.get("example:glade").waterColor());
  }

  @Test
  void colorsAreTheLow24BitsTheGameDrawsWhateverNumberTheGameHolds() {
    BiomeSpecialEffects effects =
        plainEffects()
            .waterColor(0xFF3F76E4)
            .grassColorOverride(0x1FF0000)
            .foliageColorOverride(-1)
            .build();

    Registry.Biome entry = entryOf(biome(0.8F, 0.4F, effects));

    assertEquals(4159204, entry.waterColor());
    assertEquals(OptionalInt.of(16711680), entry.grassColor());
    assertEquals(OptionalInt.of(16777215), entry.foliageColor());
  }

  @Test
  void aColorIsNamedExactlyWhenTheBiomeSetsItItself() {
    Registry.Biome both =
        entryOf(
            biome(
                0.8F, 0.4F, plainEffects().grassColorOverride(1).foliageColorOverride(2).build()));
    Registry.Biome grass = entryOf(biome(0.8F, 0.4F, plainEffects().grassColorOverride(1).build()));
    Registry.Biome foliage =
        entryOf(biome(0.8F, 0.4F, plainEffects().foliageColorOverride(2).build()));
    Registry.Biome neither = entryOf(biome(0.8F, 0.4F, plainEffects().build()));

    assertEquals(OptionalInt.of(1), both.grassColor());
    assertEquals(OptionalInt.of(2), both.foliageColor());
    assertEquals(OptionalInt.of(1), grass.grassColor());
    assertEquals(OptionalInt.empty(), grass.foliageColor());
    assertEquals(OptionalInt.empty(), foliage.grassColor());
    assertEquals(OptionalInt.of(2), foliage.foliageColor());
    assertEquals(OptionalInt.empty(), neither.grassColor());
    assertEquals(OptionalInt.empty(), neither.foliageColor());
  }

  @Test
  void theSwampSetsItsFoliageAndNotItsGrassAndHasTheSwampModifier() {
    Registry.Biome swamp = BiomeDump.of(vanilla).get("minecraft:swamp");

    assertEquals(OptionalInt.of(6975545), swamp.foliageColor());
    assertEquals(OptionalInt.empty(), swamp.grassColor());
    assertEquals("swamp", swamp.grassModifier());
    assertEquals(6388580, swamp.waterColor());
  }

  @Test
  void theModifierIsTheNameTheGameGivesIt() {
    var dumped = BiomeDump.of(vanilla);

    assertEquals("dark_forest", dumped.get("minecraft:dark_forest").grassModifier());
    assertEquals("none", dumped.get("minecraft:plains").grassModifier());
  }

  @Test
  void taigaIsAtTheStepTheGamesDoublesGiveAndNotTheOneFloatsGive() {
    // Temperature 0.25 and downfall 0.8: in doubles the humidity is 0.2000000029802322 and the
    // game's step 203.99999924, which truncates to 203. In floats it is 0.2 and 204.
    Registry.Biome taiga = BiomeDump.of(vanilla).get("minecraft:taiga");
    Registry.Biome same = entryOf(biome(0.25F, 0.8F, plainEffects().build()));

    assertEquals(new Registry.Colormap(191, 203), taiga.colormap());
    assertEquals(new Registry.Colormap(191, 203), same.colormap());
  }

  @Test
  void theColormapPositionComesFromTheTemperatureAndFromTheDownfallTimesIt() {
    // Temperature 0.5 and downfall 0.5: x is (1 - 0.5) * 255 = 127.5, which truncates to 127; the
    // humidity is 0.25 and y is 0.75 * 255 = 191.25, which truncates to 191.
    assertEquals(
        new Registry.Colormap(127, 191),
        entryOf(biome(0.5F, 0.5F, plainEffects().build())).colormap());
    // The two axes are not the same number: temperature 1 and downfall 0.5 are x 0 and y 127.
    assertEquals(
        new Registry.Colormap(0, 127),
        entryOf(biome(1.0F, 0.5F, plainEffects().build())).colormap());
  }

  @Test
  void temperatureAndDownfallAreClampedToZeroAndOneBeforeTheyAreUsed() {
    assertEquals(
        new Registry.Colormap(255, 255),
        entryOf(biome(-0.5F, -1.0F, plainEffects().build())).colormap());
    assertEquals(
        new Registry.Colormap(0, 0), entryOf(biome(2.0F, 3.0F, plainEffects().build())).colormap());
    assertEquals(
        new Registry.Colormap(0, 127),
        entryOf(biome(2.0F, 0.5F, plainEffects().build())).colormap());
    assertEquals(
        new Registry.Colormap(127, 255),
        entryOf(biome(0.5F, -1.0F, plainEffects().build())).colormap());
  }
}
