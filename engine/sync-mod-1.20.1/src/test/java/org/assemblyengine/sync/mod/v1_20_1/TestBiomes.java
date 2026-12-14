package org.assemblyengine.sync.mod.v1_20_1;

import com.mojang.serialization.Lifecycle;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;

/// The game's own biomes, as the tests need them: the lookup the registry dump reads, and a
/// registry of them that a saved record is decoded against, so the tests use the biomes of the game
/// and not stand-ins.
final class TestBiomes {
  private TestBiomes() {}

  /// The biomes the vanilla data pack defines, once the game is bootstrapped.
  static HolderLookup<Biome> lookup() {
    GameBootstrap.run();
    return VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
  }

  /// A registry holding the same biomes, which a record names its biomes in.
  static Registry<Biome> registry() {
    var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
    lookup()
        .listElements()
        .forEach(holder -> registry.register(holder.key(), holder.value(), Lifecycle.stable()));
    return registry.freeze();
  }

  /// A registry access that holds the biome registry, as a level's does.
  static RegistryAccess access() {
    return new RegistryAccess.ImmutableRegistryAccess(List.of(registry()));
  }
}
