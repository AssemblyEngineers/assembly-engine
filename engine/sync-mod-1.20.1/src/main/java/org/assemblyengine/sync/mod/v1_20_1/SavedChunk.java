package org.assemblyengine.sync.mod.v1_20_1;

import com.mojang.serialization.Codec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import org.assemblyengine.sync.protocol.Content;

/// Decodes the cells and the biomes of a chunk's saved record. A chunk is `ok` for a snapshot only
/// when its record decodes.
///
/// A section is decoded with the game's own palette codec, so the packing and the palette rules are
/// the game's. A block or a biome the game does not know, or a section that is missing or
/// malformed, makes the whole record undecodable: its cells are unknown, never air. A section that
/// saves no biomes holds plains, as the game reads it.
final class SavedChunk {
  /// Inputs for reading a saved record into the chunk's cells and biomes.
  ///
  /// The section bounds and chunk coordinates come from the dimension and chunk being read.
  ///
  /// @param biomeRegistry the registry of the level's biomes, which names the ones a record holds
  record ReadInput(
      CompoundTag record,
      int minSection,
      int maxSection,
      int cx,
      int cz,
      Consumer<Content> cells,
      Consumer<String> biomes,
      Registry<Biome> biomeRegistry) {}

  /// The two palettes of a section of a record, each decoded.
  private record Section(
      PalettedContainerRO<BlockState> states, PalettedContainerRO<Holder<Biome>> biomes) {}

  private static final int SECTION = 16;
  private static final int BIOME_SIDE = 4;
  private static final String BLOCK_STATES = "block_states";
  private static final String BIOMES = "biomes";
  private static final String PALETTE = "palette";
  private static final String SECTIONS = "sections";
  private static final String BLOCK_ENTITIES = "block_entities";
  private static final String[] METADATA = {"id", "x", "y", "z", "keepPacked"};

  private final Codec<PalettedContainerRO<BlockState>> sectionCodec =
      PalettedContainer.codecRO(
          Block.BLOCK_STATE_REGISTRY,
          BlockState.CODEC,
          PalettedContainer.Strategy.SECTION_STATES,
          Blocks.AIR.defaultBlockState());

  /// Gives the cells of a record to the first consumer: y from the lowest section up and, in each
  /// layer, z and then x ascending; and then the biome of each biome cell to the second: the same
  /// order, in blocks of 4 by 4 by 4 cells. Returns false, giving nothing, when the record does not
  /// decode.
  ///
  /// @param input the record, dimension bounds, chunk coordinates and consumers
  boolean read(ReadInput input) {
    Optional<List<Section>> decoded =
        decodeSections(
            input.record(), input.minSection(), input.maxSection(), input.biomeRegistry());
    if (decoded.isEmpty()) {
      return false;
    }

    List<Section> sections = decoded.get();
    giveCells(input, sections);
    giveBiomes(input, sections);
    return true;
  }

  /// Gives the cells of the decoded sections to the consumer of the cells.
  private static void giveCells(ReadInput input, List<Section> sections) {
    Map<Long, CompoundTag> entities = entitiesOf(input.record());
    var cache = new HashMap<BlockState, Content>();
    var at = new BlockPos.MutableBlockPos();

    for (int index = 0; index < sections.size(); index++) {
      for (int y = 0; y < SECTION; y++) {
        for (int z = 0; z < SECTION; z++) {
          for (int x = 0; x < SECTION; x++) {
            at.set(
                input.cx() * SECTION + x,
                (input.minSection() + index) * SECTION + y,
                input.cz() * SECTION + z);
            BlockState state = sections.get(index).states().get(x, y, z);
            input.cells().accept(CellContents.of(state, cache, () -> dataAt(entities, at)));
          }
        }
      }
    }
  }

  /// Gives the biome of every biome cell of the decoded sections to the consumer of the biomes.
  private static void giveBiomes(ReadInput input, List<Section> sections) {
    for (Section section : sections) {
      for (int y = 0; y < BIOME_SIDE; y++) {
        for (int z = 0; z < BIOME_SIDE; z++) {
          for (int x = 0; x < BIOME_SIDE; x++) {
            input.biomes().accept(BiomeIds.of(section.biomes().get(x, y, z)));
          }
        }
      }
    }
  }

  /// The sections of the dimension, bottom to top, or nothing when one is missing or does not
  /// decode. A section outside the dimension, which holds only light, is not needed.
  private Optional<List<Section>> decodeSections(
      CompoundTag record, int minSection, int maxSection, Registry<Biome> biomeRegistry) {
    var biomeCodec = biomeCodec(biomeRegistry);
    var byY = new LinkedHashMap<Integer, Section>();
    for (Tag entry : record.getList(SECTIONS, Tag.TAG_COMPOUND)) {
      CompoundTag section = (CompoundTag) entry;
      CompoundTag blockStates = section.getCompound(BLOCK_STATES);
      if (knowsEveryState(blockStates)) {
        Optional<PalettedContainerRO<BlockState>> states =
            sectionCodec.parse(NbtOps.INSTANCE, blockStates).result();
        Optional<PalettedContainerRO<Holder<Biome>>> biomes =
            decodeBiomes(section, biomeCodec, biomeRegistry);
        if (states.isPresent() && biomes.isPresent()) {
          byY.put((int) section.getByte("Y"), new Section(states.get(), biomes.get()));
        }
      }
    }

    var ordered = new ArrayList<Section>();
    for (int y = minSection; y < maxSection; y++) {
      Section section = byY.get(y);
      if (section == null) {
        return Optional.empty();
      }
      ordered.add(section);
    }

    return Optional.of(ordered);
  }

  /// The biomes of a section, or plains throughout when it saves none, as the game reads it.
  private static Optional<PalettedContainerRO<Holder<Biome>>> decodeBiomes(
      CompoundTag section,
      Codec<PalettedContainerRO<Holder<Biome>>> codec,
      Registry<Biome> biomeRegistry) {
    if (!section.contains(BIOMES, Tag.TAG_COMPOUND)) {
      return Optional.of(
          new PalettedContainer<>(
              biomeRegistry.asHolderIdMap(),
              biomeRegistry.getHolderOrThrow(Biomes.PLAINS),
              PalettedContainer.Strategy.SECTION_BIOMES));
    }
    return codec.parse(NbtOps.INSTANCE, section.getCompound(BIOMES)).result();
  }

  /// The game's codec of a section's biomes, over the level's own biome registry.
  private static Codec<PalettedContainerRO<Holder<Biome>>> biomeCodec(
      Registry<Biome> biomeRegistry) {
    return PalettedContainer.codecRO(
        biomeRegistry.asHolderIdMap(),
        biomeRegistry.holderByNameCodec(),
        PalettedContainer.Strategy.SECTION_BIOMES,
        biomeRegistry.getHolderOrThrow(Biomes.PLAINS));
  }

  /// Whether the game knows every block a section's palette names, and every property value it
  /// sets. The game's own codec reads a block it does not know as air, because the block registry
  /// has a default, and a property value it does not know as the block's default. Either would put
  /// a state in a cell that the record never held, and a cell the game cannot read is unknown. A
  /// property a palette entry leaves out takes its default, as the game does on every load.
  private static boolean knowsEveryState(CompoundTag blockStates) {
    for (Tag entry : blockStates.getList(PALETTE, Tag.TAG_COMPOUND)) {
      CompoundTag saved = (CompoundTag) entry;
      ResourceLocation name = ResourceLocation.tryParse(saved.getString("Name"));
      Optional<Block> block =
          name == null ? Optional.empty() : BuiltInRegistries.BLOCK.getOptional(name);
      if (!block
          .map(value -> knowsEveryProperty(value, saved.getCompound("Properties")))
          .orElse(false)) {
        return false;
      }
    }
    return true;
  }

  /// Whether each property a palette entry sets is one of the block's, with a value it declares.
  private static boolean knowsEveryProperty(Block block, CompoundTag saved) {
    for (String name : saved.getAllKeys()) {
      Property<?> property = block.getStateDefinition().getProperty(name);
      if (property == null || property.getValue(saved.getString(name)).isEmpty()) {
        return false;
      }
    }
    return true;
  }

  /// The saved block entities by the position they sit at.
  private static Map<Long, CompoundTag> entitiesOf(CompoundTag record) {
    var entities = new LinkedHashMap<Long, CompoundTag>();
    for (Tag entry : record.getList(BLOCK_ENTITIES, Tag.TAG_COMPOUND)) {
      CompoundTag entity = (CompoundTag) entry;
      long at = BlockPos.asLong(entity.getInt("x"), entity.getInt("y"), entity.getInt("z"));
      entities.put(at, entity);
    }
    return entities;
  }

  /// The data of the block entity at a position, without its metadata, or an empty compound when
  /// the record holds none: the game gives such a block a new, default block entity on load.
  private static CompoundTag dataAt(Map<Long, CompoundTag> entities, BlockPos at) {
    CompoundTag entity = entities.get(at.asLong());
    if (entity == null) {
      return new CompoundTag();
    }
    CompoundTag data = entity.copy();
    for (String metadata : METADATA) {
      data.remove(metadata);
    }
    return data;
  }
}
