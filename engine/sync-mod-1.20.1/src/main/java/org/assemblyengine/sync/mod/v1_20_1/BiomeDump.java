package org.assemblyengine.sync.mod.v1_20_1;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalInt;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSpecialEffects;
import org.assemblyengine.sync.protocol.Registry;

/// Dumps the biomes of the game for `GET /v1/registry`: every biome the server's registry holds, a
/// mod's or a data pack's among them, with the colors the game draws it in.
///
/// The protocol's JSON holds integers only, so the mod works out what the game computes from
/// floating-point numbers: the position at which the game reads the grass and foliage colormaps. It
/// works it out the way the game does, in doubles from the biome's own temperature and downfall,
/// because a float where the game uses a double puts some biomes one step off.
final class BiomeDump {
  private static final int COLOR_MASK = 0xFFFFFF;
  private static final double COLORMAP_EXTENT = 255.0;

  private BiomeDump() {}

  /// The entry of each biome of the lookup, by the biome's id.
  static Map<String, Registry.Biome> of(HolderLookup<Biome> biomes) {
    var entries = new LinkedHashMap<String, Registry.Biome>();
    biomes
        .listElements()
        .forEach(
            holder -> entries.put(holder.key().location().toString(), entryOf(holder.value())));
    return entries;
  }

  /// One biome's entry: its water color, the grass and foliage colors it sets itself, the name of
  /// its grass color modifier, and its position in the colormaps.
  static Registry.Biome entryOf(Biome biome) {
    BiomeSpecialEffects effects = biome.getSpecialEffects();
    OptionalInt grass =
        effects
            .getGrassColorOverride()
            .map(c -> OptionalInt.of(drawn(c)))
            .orElse(OptionalInt.empty());
    OptionalInt foliage =
        effects
            .getFoliageColorOverride()
            .map(c -> OptionalInt.of(drawn(c)))
            .orElse(OptionalInt.empty());
    return new Registry.Biome(
        drawn(effects.getWaterColor()),
        grass,
        foliage,
        effects.getGrassColorModifier().getName(),
        colormapOf(biome));
  }

  /// The color as the game draws it: the game takes any whole number and uses its low 24 bits.
  private static int drawn(int color) {
    return color & COLOR_MASK;
  }

  /// Where the game reads both colormaps for the biome: along the temperature and, from the
  /// downfall times the temperature, down the humidity, as `GrassColor.get` and `FoliageColor.get`
  /// compute them from the biome's temperature and downfall clamped to 0 to 1.
  private static Registry.Colormap colormapOf(Biome biome) {
    double temperature = Mth.clamp(biome.getBaseTemperature(), 0.0F, 1.0F);
    double humidity = Mth.clamp(downfallOf(biome), 0.0F, 1.0F);
    humidity *= temperature;
    int x = (int) ((1.0 - temperature) * COLORMAP_EXTENT);
    int y = (int) ((1.0 - humidity) * COLORMAP_EXTENT);
    return new Registry.Colormap(x, y);
  }

  /// The biome's downfall, which the game keeps in a field with no accessor. The codec that sends
  /// the biome to a client writes it, for every biome the game can sync.
  private static float downfallOf(Biome biome) {
    var encoded =
        Biome.NETWORK_CODEC.encodeStart(NbtOps.INSTANCE, biome).getOrThrow(false, e -> {});
    return ((CompoundTag) encoded).getFloat("downfall");
  }
}
