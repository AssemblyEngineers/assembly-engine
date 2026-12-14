package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/// Pins how a chunk's saved record is read for a snapshot, with records built by the game's own
/// codec: the order of the cells, block entities with and without saved data, and a record that
/// does not decode.
@ExtendWith(GameBootstrap.class)
class SavedChunkTest {
  /// Inputs for reading a saved chunk in a test.
  private record ChunkInput(CompoundTag record, int minSection, int maxSection, int cx, int cz) {}

  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());
  private static final Content STONE = new Content.Plain("minecraft:stone", Map.of());
  private static final int SECTION_CELLS = 16 * 16 * 16;

  private static PalettedContainer<BlockState> container(BlockState fill) {
    return new PalettedContainer<>(
        Block.BLOCK_STATE_REGISTRY, fill, PalettedContainer.Strategy.SECTION_STATES);
  }

  private static CompoundTag section(int y, PalettedContainer<BlockState> states) {
    var codec =
        PalettedContainer.codecRW(
            Block.BLOCK_STATE_REGISTRY,
            BlockState.CODEC,
            PalettedContainer.Strategy.SECTION_STATES,
            Blocks.AIR.defaultBlockState());
    var section = new CompoundTag();
    section.putByte("Y", (byte) y);
    section.put("block_states", codec.encodeStart(NbtOps.INSTANCE, states).result().orElseThrow());
    return section;
  }

  private static CompoundTag record(CompoundTag... sections) {
    var record = new CompoundTag();
    var list = new ListTag();
    for (CompoundTag section : sections) {
      list.add(section);
    }
    record.put("sections", list);
    return record;
  }

  private static final Registry<Biome> BIOMES = TestBiomes.registry();

  private static PalettedContainer<Holder<Biome>> biomeContainer(ResourceKey<Biome> fill) {
    return new PalettedContainer<>(
        BIOMES.asHolderIdMap(),
        BIOMES.getHolderOrThrow(fill),
        PalettedContainer.Strategy.SECTION_BIOMES);
  }

  private static CompoundTag sectionWithBiomes(int y, PalettedContainer<Holder<Biome>> biomes) {
    var codec =
        PalettedContainer.codecRW(
            BIOMES.asHolderIdMap(),
            BIOMES.holderByNameCodec(),
            PalettedContainer.Strategy.SECTION_BIOMES,
            BIOMES.getHolderOrThrow(Biomes.PLAINS));
    var section = section(y, container(Blocks.AIR.defaultBlockState()));
    section.put("biomes", codec.encodeStart(NbtOps.INSTANCE, biomes).result().orElseThrow());
    return section;
  }

  private static List<Content> cellsOf(ChunkInput input) {
    var cells = new ArrayList<Content>();
    boolean read = readInto(input, cells, new ArrayList<>());

    assertTrue(read, "the record decodes");

    return cells;
  }

  private static List<String> biomesOf(ChunkInput input) {
    var biomes = new ArrayList<String>();
    boolean read = readInto(input, new ArrayList<>(), biomes);

    assertTrue(read, "the record decodes");

    return biomes;
  }

  private static boolean readInto(ChunkInput input, List<Content> cells, List<String> biomes) {
    return new SavedChunk()
        .read(
            new SavedChunk.ReadInput(
                input.record(),
                input.minSection(),
                input.maxSection(),
                input.cx(),
                input.cz(),
                cells::add,
                biomes::add,
                BIOMES));
  }

  @Test
  void cellsComeLayerByLayerWithZThenXAscending() {
    var states = container(Blocks.AIR.defaultBlockState());
    states.set(1, 0, 0, Blocks.STONE.defaultBlockState());
    states.set(0, 0, 1, Blocks.DIRT.defaultBlockState());
    states.set(0, 1, 0, Blocks.GOLD_BLOCK.defaultBlockState());

    List<Content> cells = cellsOf(new ChunkInput(record(section(0, states)), 0, 1, 0, 0));

    // A cell's place in the order is y * 256 + z * 16 + x.
    assertEquals(SECTION_CELLS, cells.size());
    assertEquals(AIR, cells.get(0));
    assertEquals(STONE, cells.get(1));
    assertEquals(new Content.Plain("minecraft:dirt", Map.of()), cells.get(16));
    assertEquals(new Content.Plain("minecraft:gold_block", Map.of()), cells.get(256));
  }

  @Test
  void sectionsAreReadFromTheLowestUpAndABlockEntityKeepsItsSavedData() {
    var upper = container(Blocks.AIR.defaultBlockState());
    upper.set(0, 0, 0, Blocks.CHEST.defaultBlockState());
    var chest = new CompoundTag();
    chest.putString("id", "minecraft:chest");
    chest.putInt("x", 16);
    chest.putInt("y", 16);
    chest.putInt("z", -16);
    chest.put("Items", new ListTag());
    var record = record(section(0, container(Blocks.STONE.defaultBlockState())), section(1, upper));
    var entities = new ListTag();
    entities.add(chest);
    record.put("block_entities", entities);

    // The chunk is [1, -1], so the first cell of its second section is block (16, 16, -16).
    List<Content> cells = cellsOf(new ChunkInput(record, 0, 2, 1, -1));

    var expectedChest =
        new Content.WithPayload(
            "minecraft:chest",
            Map.of("facing", "north", "type", "single", "waterlogged", "false"),
            "CgAACQAFSXRlbXMAAAAAAAA=");
    assertEquals(2 * SECTION_CELLS, cells.size());
    assertEquals(STONE, cells.get(0));
    assertEquals(STONE, cells.get(SECTION_CELLS - 1));
    assertEquals(expectedChest, cells.get(SECTION_CELLS));
    assertEquals(AIR, cells.get(SECTION_CELLS + 1));
  }

  @Test
  void aBlockEntityWithNoSavedDataHasAnEmptyCompoundAsItsPayload() {
    var states = container(Blocks.AIR.defaultBlockState());
    states.set(0, 0, 0, Blocks.CHEST.defaultBlockState());

    List<Content> cells = cellsOf(new ChunkInput(record(section(0, states)), 0, 1, 0, 0));

    // The root compound, an empty name, and the end of an empty compound: 0a 0000 00.
    assertEquals(Optional.of("CgAAAA=="), cells.get(0).optionalPayload());
  }

  @Test
  void theMetadataOfASavedBlockEntityIsNotPartOfThePayload() {
    var states = container(Blocks.AIR.defaultBlockState());
    states.set(0, 0, 0, Blocks.CHEST.defaultBlockState());
    var chest = new CompoundTag();
    chest.putString("id", "minecraft:chest");
    chest.putInt("x", 0);
    chest.putInt("y", 0);
    chest.putInt("z", 0);
    chest.put("CustomName", StringTag.valueOf("Spare"));
    var entities = new ListTag();
    entities.add(chest);
    var record = record(section(0, states));
    record.put("block_entities", entities);

    List<Content> cells = cellsOf(new ChunkInput(record, 0, 1, 0, 0));

    var onlyTheData = new CompoundTag();
    onlyTheData.put("CustomName", StringTag.valueOf("Spare"));
    assertEquals(Optional.of(Payloads.of(onlyTheData)), cells.get(0).optionalPayload());
  }

  @Test
  void aBlockTheGameDoesNotKnowMakesTheRecordUndecodableNotAir() {
    var palette = new ListTag();
    var unknown = new CompoundTag();
    unknown.putString("Name", "example:nothing");
    palette.add(unknown);
    var states = new CompoundTag();
    states.put("palette", palette);
    var section = new CompoundTag();
    section.putByte("Y", (byte) 0);
    section.put("block_states", states);

    var cells = new ArrayList<Content>();
    boolean read =
        new SavedChunk()
            .read(
                new SavedChunk.ReadInput(
                    record(section), 0, 1, 0, 0, cells::add, biome -> {}, BIOMES));

    assertFalse(read);
    assertTrue(cells.isEmpty());
  }

  @Test
  void aPropertyValueTheGameDoesNotKnowMakesTheRecordUndecodableNotADifferentState() {
    var chest = new CompoundTag();
    chest.putString("Name", "minecraft:chest");
    var properties = new CompoundTag();
    properties.putString("facing", "up");
    chest.put("Properties", properties);
    var palette = new ListTag();
    palette.add(chest);
    var states = new CompoundTag();
    states.put("palette", palette);
    var section = new CompoundTag();
    section.putByte("Y", (byte) 0);
    section.put("block_states", states);

    var cells = new ArrayList<Content>();
    boolean read =
        new SavedChunk()
            .read(
                new SavedChunk.ReadInput(
                    record(section), 0, 1, 0, 0, cells::add, biome -> {}, BIOMES));

    assertFalse(read);
    assertTrue(cells.isEmpty());
  }

  @Test
  void aMissingSectionMakesTheRecordUndecodableAndNothingIsGivenBeforeItIsKnown() {
    var cells = new ArrayList<Content>();
    var biomes = new ArrayList<String>();
    CompoundTag onlyTheLowerSection =
        record(section(0, container(Blocks.STONE.defaultBlockState())));

    boolean read =
        new SavedChunk()
            .read(
                new SavedChunk.ReadInput(
                    onlyTheLowerSection, 0, 2, 0, 0, cells::add, biomes::add, BIOMES));

    assertFalse(read);
    assertTrue(cells.isEmpty());
    assertTrue(biomes.isEmpty());
  }

  @Test
  void biomesComeInBlocksOfFourLayerByLayerWithZThenXAscending() {
    var biomes = biomeContainer(Biomes.PLAINS);
    biomes.set(1, 0, 0, BIOMES.getHolderOrThrow(Biomes.DESERT));
    biomes.set(0, 0, 1, BIOMES.getHolderOrThrow(Biomes.SWAMP));
    biomes.set(0, 1, 0, BIOMES.getHolderOrThrow(Biomes.TAIGA));
    var record = record(sectionWithBiomes(0, biomes));

    List<String> given = biomesOf(new ChunkInput(record, 0, 1, 0, 0));

    // A biome cell's place in the order is y * 16 + z * 4 + x, 64 to a section.
    assertEquals(64, given.size());
    assertEquals("minecraft:plains", given.get(0));
    assertEquals("minecraft:desert", given.get(1));
    assertEquals("minecraft:swamp", given.get(4));
    assertEquals("minecraft:taiga", given.get(16));
    assertEquals("minecraft:plains", given.get(17));
  }

  @Test
  void theBiomesOfTheSectionsComeFromTheLowestUp() {
    var lower = biomeContainer(Biomes.DESERT);
    var upper = biomeContainer(Biomes.SWAMP);
    var record = record(sectionWithBiomes(0, lower), sectionWithBiomes(1, upper));

    List<String> given = biomesOf(new ChunkInput(record, 0, 2, 0, 0));

    assertEquals(128, given.size());
    assertEquals("minecraft:desert", given.get(0));
    assertEquals("minecraft:desert", given.get(63));
    assertEquals("minecraft:swamp", given.get(64));
    assertEquals("minecraft:swamp", given.get(127));
  }

  @Test
  void aSectionThatSavesNoBiomesHoldsPlainsAsTheGameReadsIt() {
    var record = record(section(0, container(Blocks.STONE.defaultBlockState())));

    List<String> given = biomesOf(new ChunkInput(record, 0, 1, 0, 0));

    assertEquals(64, given.size());
    assertEquals(List.of("minecraft:plains"), given.stream().distinct().toList());
  }

  @Test
  void aBiomeTheGameDoesNotKnowMakesTheRecordUndecodableNotPlains() {
    var palette = new ListTag();
    palette.add(StringTag.valueOf("example:nowhere"));
    var unknown = new CompoundTag();
    unknown.put("palette", palette);
    var section = section(0, container(Blocks.STONE.defaultBlockState()));
    section.put("biomes", unknown);
    var cells = new ArrayList<Content>();
    var biomes = new ArrayList<String>();

    boolean read =
        new SavedChunk()
            .read(
                new SavedChunk.ReadInput(
                    record(section), 0, 1, 0, 0, cells::add, biomes::add, BIOMES));

    assertFalse(read);
    assertTrue(cells.isEmpty());
    assertTrue(biomes.isEmpty());
  }

  @Test
  void aSectionWhoseBiomesAreNotACompoundIsReadAsPlains() {
    var section = section(0, container(Blocks.STONE.defaultBlockState()));
    section.putString("biomes", "minecraft:desert");

    List<String> given = biomesOf(new ChunkInput(record(section), 0, 1, 0, 0));

    assertEquals(List.of("minecraft:plains"), given.stream().distinct().toList());
  }

  @Test
  void aSectionBelowTheDimensionThatHoldsOnlyLightIsNotNeeded() {
    var lightOnly = new CompoundTag();
    lightOnly.putByte("Y", (byte) -1);
    var record = record(lightOnly, section(0, container(Blocks.STONE.defaultBlockState())));

    List<Content> cells = cellsOf(new ChunkInput(record, 0, 1, 0, 0));

    assertEquals(SECTION_CELLS, cells.size());
  }
}
