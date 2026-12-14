package org.assemblyengine.sync.mod.v1_20_1;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

/// The name a snapshot gives a biome: its resource location in the game's biome registry.
final class BiomeIds {
  private BiomeIds() {}

  /// The resource location of a biome the game holds. A biome with no place in the registry has no
  /// name to give, which a chunk of the game never holds.
  static String of(Holder<Biome> biome) {
    return biome
        .unwrapKey()
        .map(key -> key.location().toString())
        .orElseThrow(
            () -> new IllegalStateException("a chunk holds a biome that is not in the registry"));
  }
}
