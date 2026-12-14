package org.assemblyengine.sync.mod.v1_20_1;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.assemblyengine.sync.protocol.Registry;

/// Dumps the block registry for `GET /v1/registry`: every block the game registers, with the values
/// of each property in the order the game declares them, and the support and the partner of each
/// state that has one, the sturdy faces of each state that has any, whether the block is
/// replaceable, and whether the game excepts it from connection. It dumps the biomes beside them.
final class BlockDump {
  private BlockDump() {}

  /// The dump of the game's blocks and of the biomes the server holds, with the mods the server
  /// loaded.
  static Registry of(String game, Map<String, String> mods, HolderLookup<Biome> biomes) {
    var blocks = new LinkedHashMap<String, Registry.Family>();
    for (Block block : BuiltInRegistries.BLOCK) {
      ResourceLocation id = BuiltInRegistries.BLOCK.getKey(block);
      blocks.put(id.toString(), familyOf(id.getNamespace(), block));
    }

    return new Registry(game, mods, blocks, BiomeDump.of(biomes));
  }

  /// One block's entry: its mod, its properties with their defaults, and its block entity, support,
  /// partner, sturdy, replaceable and connection exception traits.
  private static Registry.Family familyOf(String mod, Block block) {
    BlockState initial = block.defaultBlockState();
    var properties = new LinkedHashMap<String, List<String>>();
    var defaults = new LinkedHashMap<String, String>();
    for (Property<?> property : block.getStateDefinition().getProperties()) {
      properties.put(property.getName(), valueNames(property));
      defaults.put(property.getName(), CellContents.valueName(initial, property));
    }

    return new Registry.Family(
        mod,
        new Registry.States(properties, defaults),
        new Registry.Traits(
            initial.hasBlockEntity(),
            SupportTrait.support(block),
            SupportTrait.partner(block),
            SturdyTrait.sturdy(block),
            replaceable(block),
            connectionException(block)));
  }

  /// Whether the game excepts every state of the block from connection, so that a fence, pane, bars
  /// or wall does not connect to it though its face is sturdy. The game answers from the block, in
  /// no world and at no position.
  private static boolean connectionException(Block block) {
    for (BlockState state : block.getStateDefinition().getPossibleStates()) {
      if (!Block.isExceptionForConnection(state)) {
        return false;
      }
    }
    return true;
  }

  /// Whether the game marks every state of the block replaceable and counts none as air, which the
  /// kernel knows without the dump.
  private static boolean replaceable(Block block) {
    for (BlockState state : block.getStateDefinition().getPossibleStates()) {
      if (!state.canBeReplaced() || state.isAir()) {
        return false;
      }
    }
    return true;
  }

  /// The names of a property's values in the order the game declares them.
  private static <T extends Comparable<T>> List<String> valueNames(Property<T> property) {
    var names = new ArrayList<String>();
    for (T value : property.getPossibleValues()) {
      names.add(property.getName(value));
    }
    return names;
  }
}
