package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.storage.LevelResource;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.mod.v1_20_1.mixin.ChunkMapAccessor;
import org.assemblyengine.sync.protocol.Content;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

/// Pins how a saved chunk record is classified for a snapshot: the status of a record the game
/// reads, and the difference between a chunk never saved (`ungenerated`) and a record the game's
/// storage cannot read (`unreadable`), with region files written by the game's own `RegionFile` and
/// then damaged the ways the game reports as "no data".
@ExtendWith(GameBootstrap.class)
class ChunkStoreTest {
  private static final int SECTOR = 4096;
  private static final int CX = 3;
  private static final int CZ = 5;

  @TempDir Path folder;

  private static CompoundTag withStatus(String status) {
    var record = new CompoundTag();
    record.putString("Status", status);
    return record;
  }

  @Test
  void aRecordIsFullExactlyWhenItsStatusIsFull() {
    assertEquals(
        ChunkRecord.FULL, ChunkStore.classify(() -> Optional.of(withStatus("minecraft:full")), 0));
    assertEquals(
        ChunkRecord.BELOW_FULL,
        ChunkStore.classify(() -> Optional.of(withStatus("minecraft:features")), 0));
    assertEquals(
        ChunkRecord.BELOW_FULL,
        ChunkStore.classify(() -> Optional.of(withStatus("minecraft:empty")), 0));
    assertEquals(
        ChunkRecord.BELOW_FULL,
        ChunkStore.classify(() -> Optional.of(withStatus("minecraft:FULL")), 0));
  }

  @Test
  void aRecordWithNoTextStatusIsUnreadable() {
    var wrongType = new CompoundTag();
    wrongType.putInt("Status", 7);

    assertEquals(
        ChunkRecord.UNREADABLE, ChunkStore.classify(() -> Optional.of(new CompoundTag()), 0));
    assertEquals(ChunkRecord.UNREADABLE, ChunkStore.classify(() -> Optional.of(wrongType), 0));
  }

  @Test
  void aRecordTheStorageReadIsClassifiedWhateverTheHeaderSays() {
    assertEquals(
        ChunkRecord.FULL,
        ChunkStore.classify(() -> Optional.of(withStatus("minecraft:full")), 0x201));
  }

  @Test
  void nothingReadAndNoEntryIsUngenerated() {
    assertEquals(ChunkRecord.ABSENT, ChunkStore.classify(Optional::empty, 0));
  }

  @Test
  void nothingReadButAnEntryIsUnreadable() {
    assertEquals(ChunkRecord.UNREADABLE, ChunkStore.classify(Optional::empty, 0x201));
    assertEquals(ChunkRecord.UNREADABLE, ChunkStore.classify(Optional::empty, -1));
  }

  /// An empty region file is a fresh region to the game, so a chunk of it is `ungenerated`. The
  /// store's read of it comes last, as the game pads the file when it closes it.
  @Test
  void aChunkNeverSavedHasNoEntryWhetherTheFileIsMissingEmptyOrHoldsOthers() throws IOException {
    Path missing = folder.resolve("missing.mca");
    Path empty = Files.createFile(folder.resolve("empty.mca"));
    Path others = region("others");
    save(others, new ChunkPos(CX + 1, CZ), withStatus("minecraft:full"));

    assertEquals(0, ChunkStore.headerEntry(missing, CX, CZ).orElseThrow());
    assertEquals(0, ChunkStore.headerEntry(empty, CX, CZ).orElseThrow());
    assertEquals(0, ChunkStore.headerEntry(others, CX, CZ).orElseThrow());
    assertNotEquals(0, ChunkStore.headerEntry(others, CX + 1, CZ).orElseThrow());
    assertEquals(Optional.empty(), gameReads(missing, new ChunkPos(CX, CZ)));
    assertEquals(Optional.empty(), gameReads(others, new ChunkPos(CX, CZ)));
    assertEquals(ChunkRecord.ABSENT, classifyAsTheStoreDoes(empty, new ChunkPos(CX, CZ)));
  }

  @Test
  void aSavedRecordTheGameReadsIsFound() throws IOException {
    Path file = region("healthy");
    var pos = new ChunkPos(CX, CZ);
    save(file, pos, withStatus("minecraft:full"));

    Optional<CompoundTag> read = gameReads(file, pos);

    assertTrue(read.isPresent());
    assertEquals(ChunkRecord.FULL, classifyAsTheStoreDoes(file, pos));
  }

  @Test
  void aCompleteAllOnesEntryUsesTheQueuedRecord() throws IOException {
    Path file = region("queued");
    Files.write(file, new byte[2 * SECTOR]);
    overwrite(file, (CX + CZ * 32L) * Integer.BYTES, new byte[] {-1, -1, -1, -1});

    assertEquals(
        ChunkRecord.FULL,
        ChunkStore.recordOf(file, CX, CZ, () -> Optional.of(withStatus("minecraft:full"))));
    assertEquals(
        ChunkRecord.BELOW_FULL,
        ChunkStore.recordOf(file, CX, CZ, () -> Optional.of(withStatus("minecraft:features"))));
    assertEquals(ChunkRecord.UNREADABLE, ChunkStore.recordOf(file, CX, CZ, Optional::empty));
  }

  @Test
  void aRecordAllocatedButWithItsSectorZeroedIsUnreadable() throws IOException {
    Path file = region("zeroed");
    var pos = new ChunkPos(CX, CZ);
    save(file, pos, withStatus("minecraft:full"));
    overwrite(file, 2L * SECTOR, new byte[SECTOR]);

    assertUnreadable(file, pos);
    assertGameReadsNothing(file, pos);
  }

  @Test
  void aRecordWhoseStreamIsTruncatedIsUnreadable() throws IOException {
    Path file = region("truncated");
    var pos = new ChunkPos(CX, CZ);
    save(file, pos, withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(2L * SECTOR + 10);
    }

    assertUnreadable(file, pos);
  }

  @Test
  void aRecordWhoseFileEndsRightAfterTheHeaderIsUnreadable() throws IOException {
    Path file = region("stream-missing");
    var pos = new ChunkPos(CX, CZ);
    save(file, pos, withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(2L * SECTOR);
    }

    assertUnreadable(file, pos);
    assertGameReadsNothing(file, pos);
  }

  @Test
  void aRecordWithAnUnknownStreamVersionIsUnreadable() throws IOException {
    Path file = region("version");
    var pos = new ChunkPos(CX, CZ);
    save(file, pos, withStatus("minecraft:full"));
    // The five bytes at the start of the chunk's sector are its length and its compression id.
    overwrite(file, 2L * SECTOR + Integer.BYTES, new byte[] {99});

    assertUnreadable(file, pos);
    assertGameReadsNothing(file, pos);
  }

  @Test
  void aRecordWhoseExternalFileIsMissingIsUnreadable() throws IOException {
    Path file = region("external");
    var pos = new ChunkPos(CX, CZ);
    var big = new CompoundTag();
    big.putString("Status", "minecraft:full");
    byte[] bytes = new byte[1_500_000];
    new Random(26).nextBytes(bytes);
    big.put("padding", new ByteArrayTag(bytes));
    save(file, pos, big);
    Path external = file.resolveSibling("c." + CX + "." + CZ + ".mcc");
    assertTrue(Files.exists(external), "the record is too large to live in the region");
    Files.delete(external);

    assertUnreadable(file, pos);
    assertGameReadsNothing(file, pos);
  }

  @Test
  void aRegionFileCutShortBeforeTheChunksEntryIsUnreadable() throws IOException {
    Path file = region("short-header");
    var pos = new ChunkPos(31, 31);
    save(file, pos, withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(100);
    }

    assertUnreadable(file, pos);
  }

  /// A region file of 1 to 4,095 bytes makes every chunk of it `unreadable`, the ones it saved and
  /// the ones it did not.
  @Test
  void aDamagedHeaderIsAnsweredWithoutTheGameOpeningTheFileForAnyChunk() throws IOException {
    // Cut inside the table: the entry of chunk (0, 0) survives, the entry of chunk (24, 0) is the
    // last four bytes that do, and the entries of chunks (25, 0) and (31, 31) are gone.
    assertAnyChunkIsAnsweredUntouched("cut-inside-table", 100);
    // Cut one byte short of the table: only the last chunk's entry is incomplete.
    assertAnyChunkIsAnsweredUntouched("cut-at-table-end", SECTOR - 1);
  }

  private void assertAnyChunkIsAnsweredUntouched(String name, long length) throws IOException {
    Path file = region(name);
    save(file, new ChunkPos(0, 0), withStatus("minecraft:full"));
    save(file, new ChunkPos(31, 31), withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(length);
    }

    byte[] before = Files.readAllBytes(file);
    var reads = new AtomicInteger();

    for (var pos :
        new ChunkPos[] {
          new ChunkPos(0, 0),
          new ChunkPos(1, 0),
          new ChunkPos(24, 0),
          new ChunkPos(25, 0),
          new ChunkPos(0, 1),
          new ChunkPos(31, 31)
        }) {
      ChunkRecord answer =
          ChunkStore.recordOf(
              file,
              pos.x,
              pos.z,
              () -> {
                reads.incrementAndGet();
                return uncheckedGameReads(file, pos);
              });

      assertEquals(ChunkRecord.UNREADABLE, answer, "chunk " + pos + " in " + name);
      assertEquals(0, reads.get(), "the storage was asked for chunk " + pos + " in " + name);
      assertArrayEquals(before, Files.readAllBytes(file), "the read changed " + name);
    }
  }

  @Test
  void aHeaderThatIsNotDamagedLetsTheStorageReadTheRecord() throws IOException {
    Path healthy = region("composed-healthy");
    var pos = new ChunkPos(CX, CZ);
    save(healthy, pos, withStatus("minecraft:full"));
    Path others = region("composed-others");
    save(others, new ChunkPos(CX + 1, CZ), withStatus("minecraft:full"));
    Path zeroed = region("composed-zeroed");
    save(zeroed, pos, withStatus("minecraft:full"));
    overwrite(zeroed, 2L * SECTOR, new byte[SECTOR]);

    assertEquals(
        ChunkRecord.FULL,
        ChunkStore.recordOf(healthy, pos.x, pos.z, () -> uncheckedGameReads(healthy, pos)));
    assertEquals(
        ChunkRecord.ABSENT,
        ChunkStore.recordOf(others, pos.x, pos.z, () -> uncheckedGameReads(others, pos)));
    assertEquals(
        ChunkRecord.UNREADABLE,
        ChunkStore.recordOf(zeroed, pos.x, pos.z, () -> uncheckedGameReads(zeroed, pos)));
  }

  @Test
  void aHeaderOfExactlyTheOffsetTableLetsTheStorageAnswerForAChunkNeverSaved() throws IOException {
    // One byte more than the 4,095-byte cut above: every entry is whole, so a zero entry is a
    // chunk never saved and only the entry that names a record is unreadable.
    Path file = region("table-only");
    save(file, new ChunkPos(0, 0), withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(SECTOR);
    }
    var never = new ChunkPos(1, 0);
    var last = new ChunkPos(31, 31);
    var reads = new AtomicInteger();

    ChunkRecord answer =
        ChunkStore.recordOf(
            file,
            never.x,
            never.z,
            () -> {
              reads.incrementAndGet();
              return uncheckedGameReads(file, never);
            });

    assertEquals(ChunkRecord.ABSENT, answer);
    assertEquals(1, reads.get(), "the storage was not asked");
    assertEquals(0, entry(file, last));
    assertNotEquals(0, entry(file, new ChunkPos(0, 0)));
  }

  /// A server whose world lives in the test's folder. The test makes it without a constructor, so
  /// the folder is set afterwards.
  static final class RootedServer extends DedicatedServer {
    Path root;

    RootedServer() {
      super(null, null, null, null, null, null, null, null);
    }

    @Override
    public Path getWorldPath(LevelResource resource) {
      return root;
    }
  }

  /// A chunk the game holds is `ok` to the snapshot whatever its region file holds, here a file
  /// whose header is damaged, which makes the same chunk `unreadable` when the game does not hold
  /// it.
  @Test
  void aChunkTheGameHoldsIsFullWhateverItsRegionFileHolds() throws IOException {
    Path file = folder.resolve("region").resolve("r.0.0.mca");
    Files.createDirectories(file.getParent());
    save(file, new ChunkPos(CX, CZ), withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(100);
    }
    byte[] before = Files.readAllBytes(file);
    RootedServer server = TicketsTest.allocate(RootedServer.class);
    server.root = folder;
    var store = new ChunkStore(server, (level, cx, cz) -> Optional.empty());
    var held = TicketsTest.chunkSource(false);
    var notHeld = TicketsTest.chunkSource(false);
    notHeld.loaded = null;

    assertEquals(ChunkRecord.UNREADABLE, store.recordOf(TicketsTest.levelOver(notHeld), CX, CZ));
    assertEquals(ChunkRecord.FULL, store.recordOf(TicketsTest.levelOver(held), CX, CZ));
    assertArrayEquals(before, Files.readAllBytes(file), "the read changed the region file");
  }

  /// A level of two sections over a chunk source, which is all a read of a chunk held in memory
  /// asks of it. The test makes it without a constructor, so the source is set afterwards.
  static final class LowLevel extends ServerLevel {
    ServerChunkCache source;
    int lowestBlock;

    LowLevel() {
      super(null, null, null, null, null, null, null, false, 0L, List.of(), false, null);
    }

    @Override
    public ServerChunkCache getChunkSource() {
      return source;
    }

    @Override
    public ResourceKey<Level> dimension() {
      return Level.OVERWORLD;
    }

    @Override
    public RegistryAccess registryAccess() {
      return TestBiomes.access();
    }

    @Override
    public int getMinBuildHeight() {
      return lowestBlock;
    }

    @Override
    public int getMaxBuildHeight() {
      return lowestBlock + 2 * 16;
    }
  }

  /// A chunk of gold blocks, standing for the copy in memory of a chunk a transaction wrote. The
  /// test makes it without a constructor.
  static final class GoldChunk extends LevelChunk {
    GoldChunk() {
      super(null, null);
    }

    @Override
    public ChunkPos getPos() {
      return new ChunkPos(CX, CZ);
    }

    @Override
    public BlockState getBlockState(BlockPos at) {
      return Blocks.GOLD_BLOCK.defaultBlockState();
    }

    @Override
    public Holder<Biome> getNoiseBiome(int x, int y, int z) {
      return COPY_BIOMES.getHolderOrThrow(copyBiomeAt(x, y, z));
    }
  }

  private static final Registry<Biome> COPY_BIOMES = TestBiomes.registry();

  /// The biome the copy in memory of a chunk holds at a position in biome cells, which differs from
  /// one position to the next so that a reader that mixes up the order or the copy is found.
  private static ResourceKey<Biome> copyBiomeAt(int x, int y, int z) {
    // The three axes weigh differently modulo five, so no two of them can be swapped unnoticed.
    return switch (Math.floorMod(x + z * 3 + y * 2, 5)) {
      case 0, 3 -> Biomes.PLAINS;
      case 1, 4 -> Biomes.DESERT;
      default -> Biomes.SWAMP;
    };
  }

  private ChunkStore storeKeeping(ChunkStore.Unsaved unsaved) {
    RootedServer server = TicketsTest.allocate(RootedServer.class);
    server.root = folder;
    return new ChunkStore(server, unsaved);
  }

  private static LowLevel levelHolding(LevelChunk loaded) {
    var source = TicketsTest.chunkSource(false);
    source.loaded = loaded;
    LowLevel level = TicketsTest.allocate(LowLevel.class);
    level.source = source;
    return level;
  }

  /// When the last ticket on a chunk ends, the game stops reporting it as loaded but keeps its
  /// changes in memory until it unloads the chunk, so the region file can still hold the cells from
  /// before them. Here the file's header is damaged, which makes the chunk `unreadable` when the
  /// game keeps nothing of it.
  @Test
  void aChunkTheGameKeepsUnsavedIsFullWhateverItsRegionFileHolds() throws IOException {
    Path file = folder.resolve("region").resolve("r.0.0.mca");
    Files.createDirectories(file.getParent());
    save(file, new ChunkPos(CX, CZ), withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(100);
    }
    byte[] before = Files.readAllBytes(file);
    LowLevel level = levelHolding(null);

    assertEquals(
        ChunkRecord.UNREADABLE,
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty()).recordOf(level, CX, CZ));
    assertEquals(
        ChunkRecord.FULL,
        storeKeeping((ignoredLevel, cx, cz) -> Optional.of(TicketsTest.allocate(GoldChunk.class)))
            .recordOf(level, CX, CZ));
    assertArrayEquals(before, Files.readAllBytes(file), "the read changed the region file");
  }

  /// The cells of a chunk the game keeps unsaved are the cells of its copy in memory, with no
  /// region file to read them from.
  @Test
  void aChunkTheGameKeepsUnsavedGivesTheCellsOfItsCopyInMemory() {
    LowLevel level = levelHolding(null);
    var cells = new ArrayList<Content>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.of(TicketsTest.allocate(GoldChunk.class)))
            .readChunk(level, CX, CZ, cells::add, biome -> {});

    assertTrue(readable);
    assertEquals(16 * 16 * 2 * 16, cells.size());
    assertEquals(
        Set.of("minecraft:gold_block"),
        cells.stream().map(Content::block).collect(Collectors.toSet()));
    assertFalse(
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty())
            .readChunk(level, CX, CZ, cells::add, biome -> {}),
        "a chunk the game keeps nothing of and that has no region file has no cells");
  }

  /// The biomes of a chunk the game holds are those of its copy in memory, one for each block of 4
  /// by 4 by 4 cells, from the lowest layer up and, in each layer, z and then x ascending.
  @Test
  void aChunkTheGameKeepsUnsavedGivesTheBiomesOfItsCopyInMemoryInOrder() {
    LowLevel level = levelHolding(null);
    var biomes = new ArrayList<String>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.of(TicketsTest.allocate(GoldChunk.class)))
            .readChunk(level, CX, CZ, cell -> {}, biomes::add);

    // The level is 32 layers tall, so 8 layers of biome cells, and the chunk is [3, 5], whose first
    // biome cell is at 12 along x and 20 along z.
    var expected = new ArrayList<String>();
    for (int y = 0; y < 8; y++) {
      for (int z = 0; z < 4; z++) {
        for (int x = 0; x < 4; x++) {
          expected.add("minecraft:" + copyBiomeAt(12 + x, y, 20 + z).location().getPath());
        }
      }
    }
    assertTrue(readable);
    assertEquals(128, biomes.size());
    assertEquals(expected, biomes);
    assertEquals(3, Set.copyOf(biomes).size(), "the copy holds three biomes");
  }

  /// The overworld starts at -64, so its lowest layer of biome cells is -16 and not 0, and the
  /// layers asked of the game run from there.
  @Test
  void aLevelThatStartsBelowZeroGivesTheBiomesFromItsLowestLayer() {
    LowLevel level = levelHolding(null);
    level.lowestBlock = -64;
    var biomes = new ArrayList<String>();

    storeKeeping((ignoredLevel, cx, cz) -> Optional.of(TicketsTest.allocate(GoldChunk.class)))
        .readChunk(level, CX, CZ, cell -> {}, biomes::add);

    var expected = new ArrayList<String>();
    for (int y = 0; y < 8; y++) {
      for (int z = 0; z < 4; z++) {
        for (int x = 0; x < 4; x++) {
          expected.add("minecraft:" + copyBiomeAt(12 + x, -16 + y, 20 + z).location().getPath());
        }
      }
    }
    assertEquals(expected, biomes);
  }

  /// A chunk the game holds is read from its copy alone: its cells and its biomes both come from
  /// there, though a saved record on disk holds others.
  @Test
  void aChunkTheGameHoldsTakesItsCellsAndItsBiomesFromTheCopyAndNotFromTheRecord()
      throws IOException {
    var record = savedStoneRecord();
    for (Tag section : record.getList("sections", Tag.TAG_COMPOUND)) {
      ((CompoundTag) section).put("biomes", biomesOf(Biomes.THE_VOID));
    }
    Path file = region("region");
    save(file, new ChunkPos(CX, CZ), record);
    LowLevel level = levelOverHolders(holders(), holders());
    ((MapOfHolders) level.source.chunkMap).recordFile = file;
    var cells = new ArrayList<Content>();
    var biomes = new ArrayList<String>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.of(TicketsTest.allocate(GoldChunk.class)))
            .readChunk(level, CX, CZ, cells::add, biomes::add);

    assertTrue(readable);
    assertEquals(
        Set.of("minecraft:gold_block"),
        cells.stream().map(Content::block).collect(Collectors.toSet()));
    assertFalse(biomes.contains("minecraft:the_void"));
    assertEquals(
        Set.of("minecraft:plains", "minecraft:desert", "minecraft:swamp"), Set.copyOf(biomes));
  }

  /// A saved record supplies its cells when the game holds no copy of the chunk.
  @Test
  void aSavedRecordGivesItsCells() throws IOException {
    var record = savedStoneRecord();
    Path file = region("region");
    save(file, new ChunkPos(CX, CZ), record);
    LowLevel level = levelOverHolders(holders(), holders());
    ((MapOfHolders) level.source.chunkMap).recordFile = file;
    var cells = new ArrayList<Content>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty())
            .readChunk(level, CX, CZ, cells::add, biome -> {});

    assertTrue(readable);
    assertEquals(2 * 16 * 16 * 16, cells.size());
    assertEquals(Set.of(new Content.Plain("minecraft:stone", Map.of())), Set.copyOf(cells));
  }

  /// A saved record supplies its biomes, a section after the other from the lowest up, when the
  /// game holds no copy of the chunk.
  @Test
  void aSavedRecordGivesItsBiomes() throws IOException {
    var record = savedStoneRecord();
    var sections = record.getList("sections", Tag.TAG_COMPOUND);
    sections.getCompound(0).put("biomes", biomesOf(Biomes.DESERT));
    sections.getCompound(1).put("biomes", biomesOf(Biomes.SWAMP));
    Path file = region("region");
    save(file, new ChunkPos(CX, CZ), record);
    LowLevel level = levelOverHolders(holders(), holders());
    ((MapOfHolders) level.source.chunkMap).recordFile = file;
    var biomes = new ArrayList<String>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty())
            .readChunk(level, CX, CZ, cell -> {}, biomes::add);

    assertTrue(readable);
    assertEquals(128, biomes.size());
    assertEquals(List.of("minecraft:desert"), biomes.subList(0, 64).stream().distinct().toList());
    assertEquals(List.of("minecraft:swamp"), biomes.subList(64, 128).stream().distinct().toList());
  }

  /// The encoded biomes of a section filled with one biome.
  private static Tag biomesOf(ResourceKey<Biome> fill) {
    var registry = COPY_BIOMES;
    var codec =
        PalettedContainer.codecRW(
            registry.asHolderIdMap(),
            registry.holderByNameCodec(),
            PalettedContainer.Strategy.SECTION_BIOMES,
            registry.getHolderOrThrow(Biomes.PLAINS));
    var container =
        new PalettedContainer<>(
            registry.asHolderIdMap(),
            registry.getHolderOrThrow(fill),
            PalettedContainer.Strategy.SECTION_BIOMES);
    return codec.encodeStart(NbtOps.INSTANCE, container).result().orElseThrow();
  }

  /// A saved record missing a section gives no cells and is unreadable.
  @Test
  void aSavedRecordMissingASectionGivesNoCells() throws IOException {
    var record = savedStoneRecord();
    record.getList("sections", Tag.TAG_COMPOUND).remove(1);
    Path file = region("region");
    save(file, new ChunkPos(CX, CZ), record);
    LowLevel level = levelOverHolders(holders(), holders());
    ((MapOfHolders) level.source.chunkMap).recordFile = file;
    var cells = new ArrayList<Content>();

    boolean readable =
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty())
            .readChunk(level, CX, CZ, cells::add, biome -> {});

    assertFalse(readable);
    assertTrue(cells.isEmpty());
  }

  private static CompoundTag savedStoneRecord() {
    var record = withStatus("minecraft:full");
    record.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
    var sections = new ListTag();
    for (int y = 0; y < 2; y++) {
      var block = new CompoundTag();
      block.putString("Name", "minecraft:stone");
      var palette = new ListTag();
      palette.add(block);
      var states = new CompoundTag();
      states.put("palette", palette);
      var section = new CompoundTag();
      section.putByte("Y", (byte) y);
      section.put("block_states", states);
      sections.add(section);
    }

    record.put("sections", sections);

    return record;
  }

  /// A chunk the game reports as loaded is read as it is, without the search for one it has let go
  /// of.
  @Test
  void aChunkTheGameReportsAsLoadedIsHeldWithoutSearchingTheUnsavedOnes() {
    var loaded = TicketsTest.allocate(GoldChunk.class);
    RootedServer server = TicketsTest.allocate(RootedServer.class);
    server.root = folder;
    var store =
        new ChunkStore(
            server,
            (level, cx, cz) -> {
              throw new AssertionError("the unsaved chunks were searched");
            });

    assertSame(loaded, store.held(levelHolding(loaded), CX, CZ).orElseThrow());
    assertEquals(
        Optional.empty(),
        storeKeeping((ignoredLevel, cx, cz) -> Optional.empty()).held(levelHolding(null), CX, CZ));
  }

  /// A holder whose chunk to save is the given future. The test makes it without a constructor.
  private static ChunkHolder holderSaving(CompletableFuture<ChunkAccess> save) {
    ChunkHolder holder = TicketsTest.allocate(ChunkHolder.class);
    try {
      Field field = ChunkHolder.class.getDeclaredField("chunkToSave");
      field.setAccessible(true);
      field.set(holder, save);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(e.getMessage(), e);
    }
    return holder;
  }

  private static ChunkHolder holderSaving(ChunkAccess save) {
    return holderSaving(CompletableFuture.completedFuture(save));
  }

  /// What a record the game reads gives: a cover of a level chunk that was never promoted.
  private static ImposterProtoChunk imposterOver(LevelChunk wrapped) {
    ImposterProtoChunk imposter = TicketsTest.allocate(ImposterProtoChunk.class);
    try {
      Field field = ImposterProtoChunk.class.getDeclaredField("wrapped");
      field.setAccessible(true);
      field.set(imposter, wrapped);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(e.getMessage(), e);
    }
    return imposter;
  }

  private static Long2ObjectLinkedOpenHashMap<ChunkHolder> holders(ChunkHolder... holder) {
    var map = new Long2ObjectLinkedOpenHashMap<ChunkHolder>();
    for (ChunkHolder each : holder) {
      map.put(ChunkPos.asLong(CX, CZ), each);
    }
    return map;
  }

  private static final long POS = ChunkPos.asLong(CX, CZ);

  /// The copy in memory is found in the game's map of holders, whatever the chunk's ticket level.
  @Test
  void aFullChunkToSaveInTheUpdatingHoldersIsTheCopyInMemory() {
    var chunk = TicketsTest.allocate(GoldChunk.class);

    assertSame(
        chunk, ChunkStore.unsaved(holders(holderSaving(chunk)), holders(), POS).orElseThrow());
  }

  /// A chunk whose unload has started but whose save waits in the unload queue is in the pending
  /// holders only.
  @Test
  void aFullChunkToSaveInThePendingUnloadsIsTheCopyInMemory() {
    var chunk = TicketsTest.allocate(GoldChunk.class);

    assertSame(
        chunk, ChunkStore.unsaved(holders(), holders(holderSaving(chunk)), POS).orElseThrow());
  }

  /// The game covers a chunk it loaded from a record with an imposter that has no block entities
  /// until it promotes the chunk, so such a chunk is read from its record.
  @Test
  void anImposterChunkToSaveIsNotTheCopyInMemory() {
    var imposter = imposterOver(TicketsTest.allocate(GoldChunk.class));

    assertEquals(
        Optional.empty(), ChunkStore.unsaved(holders(holderSaving(imposter)), holders(), POS));
    assertEquals(
        Optional.empty(), ChunkStore.unsaved(holders(), holders(holderSaving(imposter)), POS));
  }

  @Test
  void aChunkToSaveBelowFullOrNotReadyIsNotTheCopyInMemory() {
    var proto = TicketsTest.allocate(ProtoChunk.class);
    var unfinished = new CompletableFuture<ChunkAccess>();
    var failed = new CompletableFuture<ChunkAccess>();
    failed.completeExceptionally(new IllegalStateException("the chunk failed to load"));

    assertEquals(
        Optional.empty(), ChunkStore.unsaved(holders(holderSaving(proto)), holders(), POS));
    assertEquals(
        Optional.empty(), ChunkStore.unsaved(holders(holderSaving(unfinished)), holders(), POS));
    assertEquals(
        Optional.empty(), ChunkStore.unsaved(holders(holderSaving(failed)), holders(), POS));
    assertEquals(Optional.empty(), ChunkStore.unsaved(holders(), holders(), POS));
  }

  /// A chunk map that answers the accessor the production lookup casts it to, with the holders the
  /// test gives it. The accessor is a mixin, which the game applies, so a class of the test
  /// implements it.
  static final class MapOfHolders extends ChunkMap implements ChunkMapAccessor {
    Long2ObjectLinkedOpenHashMap<ChunkHolder> updating;
    Long2ObjectLinkedOpenHashMap<ChunkHolder> pending;
    Path recordFile;

    MapOfHolders() {
      super(null, null, null, null, null, null, null, null, null, null, null, 0, false);
    }

    @Override
    public CompletableFuture<Optional<CompoundTag>> read(ChunkPos pos) {
      return CompletableFuture.completedFuture(uncheckedGameReads(recordFile, pos));
    }

    @Override
    public ServerLevel assemblySyncLevel() {
      return null;
    }

    @Override
    public Long2ObjectLinkedOpenHashMap<ChunkHolder> assemblySyncUpdating() {
      return updating;
    }

    @Override
    public Long2ObjectLinkedOpenHashMap<ChunkHolder> assemblySyncPendingUnloads() {
      return pending;
    }
  }

  private static LowLevel levelOverHolders(
      Long2ObjectLinkedOpenHashMap<ChunkHolder> updating,
      Long2ObjectLinkedOpenHashMap<ChunkHolder> pending) {
    MapOfHolders map = TicketsTest.allocate(MapOfHolders.class);
    map.updating = updating;
    map.pending = pending;
    LowLevel level = levelHolding(null);
    try {
      Field field = ServerChunkCache.class.getField("chunkMap");
      field.setAccessible(true);
      field.set(level.source, map);
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(e.getMessage(), e);
    }
    return level;
  }

  /// The store the game gets, with the lookup of the game's holders and no stand-in for it.
  @Test
  void theStoreOfTheGameFindsTheChunkInTheHoldersItMaintains() throws IOException {
    Path file = folder.resolve("region").resolve("r.0.0.mca");
    Files.createDirectories(file.getParent());
    save(file, new ChunkPos(CX, CZ), withStatus("minecraft:full"));
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.setLength(100);
    }
    RootedServer server = TicketsTest.allocate(RootedServer.class);
    server.root = folder;
    var store = new ChunkStore(server);
    var chunk = TicketsTest.allocate(GoldChunk.class);
    var imposter = imposterOver(TicketsTest.allocate(GoldChunk.class));

    assertEquals(
        ChunkRecord.FULL,
        store.recordOf(levelOverHolders(holders(holderSaving(chunk)), holders()), CX, CZ));
    assertEquals(
        ChunkRecord.FULL,
        store.recordOf(levelOverHolders(holders(), holders(holderSaving(chunk))), CX, CZ));
    assertTrue(
        store.readChunk(
            levelOverHolders(holders(holderSaving(chunk)), holders()),
            CX,
            CZ,
            cell -> {},
            biome -> {}));
    // A chunk the game never promoted is read from its record, which here is unreadable.
    assertEquals(
        ChunkRecord.UNREADABLE,
        store.recordOf(levelOverHolders(holders(holderSaving(imposter)), holders()), CX, CZ));
    assertEquals(
        ChunkRecord.UNREADABLE, store.recordOf(levelOverHolders(holders(), holders()), CX, CZ));
  }

  private static Optional<CompoundTag> uncheckedGameReads(Path file, ChunkPos pos) {
    try {
      return gameReads(file, pos);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Path region(String name) {
    Path directory = folder.resolve(name);
    try {
      Files.createDirectories(directory);
    } catch (IOException e) {
      throw new AssertionError(e);
    }
    return directory.resolve("r.0.0.mca");
  }

  private static void save(Path file, ChunkPos pos, CompoundTag record) throws IOException {
    try (var region = new RegionFile(file, file.getParent(), false);
        DataOutputStream out = region.getChunkDataOutputStream(pos)) {
      NbtIo.write(record, out);
    }
  }

  private static void overwrite(Path file, long at, byte[] bytes) throws IOException {
    try (var raf = new RandomAccessFile(file.toFile(), "rw")) {
      raf.seek(at);
      raf.write(bytes);
    }
  }

  /// What the game's storage gives back for a chunk: its record, or nothing, which is what its
  /// region file does for a chunk with no data and for one whose data it cannot read.
  ///
  /// A stream that fails while it is decoded is a record with no status, as `recordOnDisk` gives
  /// it.
  private static Optional<CompoundTag> gameReads(Path file, ChunkPos pos) throws IOException {
    if (!Files.isRegularFile(file)) {
      return Optional.empty();
    }
    try (var region = new RegionFile(file, file.getParent(), false)) {
      DataInputStream in = region.getChunkDataInputStream(pos);
      if (in == null) {
        return Optional.empty();
      }
      try (in) {
        return Optional.of(NbtIo.read(in));
      } catch (IOException e) {
        return Optional.of(new CompoundTag());
      }
    }
  }

  private static int entry(Path file, ChunkPos pos) {
    return ChunkStore.headerEntry(file, pos.x, pos.z).orElse(-1);
  }

  /// The classification `recordOf` gives, with the game's storage reading the record.
  private static ChunkRecord classifyAsTheStoreDoes(Path file, ChunkPos pos) {
    return ChunkStore.recordOf(file, pos.x, pos.z, () -> uncheckedGameReads(file, pos));
  }

  /// Asserts that a chunk with an entry is reported as unreadable, not as a chunk never saved.
  private static void assertUnreadable(Path file, ChunkPos pos) throws IOException {
    assertNotEquals(0, entry(file, pos), "the offset table still names the record");
    assertEquals(ChunkRecord.UNREADABLE, classifyAsTheStoreDoes(file, pos));
  }

  /// Asserts what the game's storage does for these damaged records: it reads nothing, which is the
  /// case the entry exists to tell from a chunk never saved.
  private static void assertGameReadsNothing(Path file, ChunkPos pos) throws IOException {
    assertEquals(Optional.empty(), gameReads(file, pos));
  }

  @Test
  void theOffsetTableOfAHealthyFileGivesAnEntryPerChunk() throws IOException {
    Path file = region("entries");
    var first = new ChunkPos(0, 0);
    var last = new ChunkPos(31, 31);
    save(file, first, withStatus("minecraft:full"));
    save(file, last, withStatus("minecraft:full"));

    // The first chunk's entry opens the table and the last chunk's entry closes it.
    assertNotEquals(0, entry(file, first));
    assertNotEquals(0, entry(file, last));
    assertEquals(0, entry(file, new ChunkPos(1, 0)));
    assertEquals(0, entry(file, new ChunkPos(0, 1)));
  }
}
