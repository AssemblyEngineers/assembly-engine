package org.assemblyengine.sync.mod.v1_20_1;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import org.assemblyengine.sync.protocol.Content;

/// Turns a block state, and for a block entity its data, into the content a snapshot holds.
final class CellContents {
  private CellContents() {}

  /// The content of a cell. A state without a block entity is the same content wherever it sits, so
  /// it is made once and shared through the cache; a state with one gets the payload the supplier
  /// reads, and the supplier is only called then.
  static Content of(BlockState state, Map<BlockState, Content> cache, Supplier<CompoundTag> data) {
    if (!state.hasBlockEntity()) {
      return cache.computeIfAbsent(
          state, held -> new Content.Plain(blockId(held), propertiesOf(held)));
    }
    return new Content.WithPayload(blockId(state), propertiesOf(state), Payloads.of(data.get()));
  }

  private static String blockId(BlockState state) {
    return BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
  }

  /// The value of every property of a state, which a content must hold.
  private static Map<String, String> propertiesOf(BlockState state) {
    var properties = new LinkedHashMap<String, String>();
    for (Property<?> property : state.getProperties()) {
      properties.put(property.getName(), valueName(state, property));
    }
    return properties;
  }

  /// The wire name of a state's value of a property.
  static <T extends Comparable<T>> String valueName(BlockState state, Property<T> property) {
    return property.getName(state.getValue(property));
  }

  /// The block state a content names. The core checks every content against the registry before it
  /// writes one, so a block, a property or a value the game lacks is a broken invariant, and the
  /// message names none of them, because a refusal's message holds no cell.
  static BlockState stateOf(Content content) {
    Block block =
        Optional.ofNullable(ResourceLocation.tryParse(content.block()))
            .flatMap(BuiltInRegistries.BLOCK::getOptional)
            .orElseThrow(() ->
                new IllegalStateException("a content names a block the game does not register"));
    BlockState state = block.defaultBlockState();

    for (Map.Entry<String, String> value : content.properties().entrySet()) {
      Property<?> property = block.getStateDefinition().getProperty(value.getKey());
      if (property == null) {
        throw new IllegalStateException("a content names a property its block does not have");
      }
      state = withValue(state, property, value.getValue());
    }

    return state;
  }

  /// The state with one property set to the value its wire name gives.
  private static <T extends Comparable<T>> BlockState withValue(
      BlockState state, Property<T> property, String name) {
    T value =
        property
            .getValue(name)
            .orElseThrow(
                () -> new IllegalStateException("a content names a value its property lacks"));
    return state.setValue(property, value);
  }
}
