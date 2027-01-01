package org.assemblyengine.sync.mod.v1_20_1;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.mod.v1_20_1.mixin.ChunkMapAccessor;
import org.assemblyengine.sync.protocol.Content;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Reads chunks as the game stores them, for the snapshot route, without loading a chunk or making
/// the game generate terrain. A read writes no chunk data, but the game's storage pads a region
/// file with zeros to a whole number of sectors when it closes one that is not, which changes no
/// answer.
///
/// A chunk the game already holds is read in place, and so is a full chunk it still keeps in memory
/// after it stopped reporting it as loaded. The game reports a chunk as loaded only while a ticket
/// keeps it at full status. When the last ticket on a chunk ends, the game keeps the chunk and its
/// changes in memory until its level passes the edge of what stays loaded and the unload queue,
/// which is served only in the time a tick has to spare, then saves it; a ticket nearby, such as
/// the world spawn's, can hold the level in range long after the transaction. Until the unload, the
/// chunk's record on disk is the one from before its last writes and no queued save holds the newer
/// one, so reading the record would give back cells a done transaction wrote over.
///
/// Any other chunk is read from its saved record, through the game's own chunk storage so that a
/// record queued for saving is seen; a region file that does not exist is never opened, because
/// opening one creates it, and neither is one whose offset table is cut short, because closing one
/// pads the table and the chunks it lost would then read as never saved.
final class ChunkStore {
  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final int SECTION = 16;
  private static final int BIOME_SIDE = 4;
  private static final int REGION_SHIFT = 5;
  private static final int REGION_CHUNKS = 1 << REGION_SHIFT;
  private static final int REGION_MASK = REGION_CHUNKS - 1;
  private static final int OFFSET_TABLE_BYTES = REGION_CHUNKS * REGION_CHUNKS * Integer.BYTES;
  private static final String STATUS = "Status";
  private static final String FULL = "minecraft:full";

  /// How the store finds a chunk the game has let go of and not yet queued for saving.
  @FunctionalInterface
  interface Unsaved {
    /// The chunk's copy in memory, or nothing when the game keeps none.
    Optional<LevelChunk> chunk(ServerLevel level, int cx, int cz);
  }

  private final MinecraftServer server;
  private final Unsaved unsaved;
  private final SavedChunk saved = new SavedChunk();

  ChunkStore(MinecraftServer server) {
    this(server, ChunkStore::unsavedInGame);
  }

  ChunkStore(MinecraftServer server, Unsaved unsaved) {
    this.server = server;
    this.unsaved = unsaved;
  }

  /// The chunk x of a position the game packs into a long, such as a forceloaded chunk.
  static int packedX(long packed) {
    return ChunkPos.getX(packed);
  }

  /// The chunk z of a position the game packs into a long.
  static int packedZ(long packed) {
    return ChunkPos.getZ(packed);
  }

  /// What a chunk's saved record is, on the server thread.
  ChunkRecord recordOf(ServerLevel level, int cx, int cz) {
    if (held(level, cx, cz).isPresent()) {
      return ChunkRecord.FULL;
    }

    return recordOf(regionFile(level, cx, cz), cx, cz, () -> recordOnDisk(level, cx, cz));
  }

  /// What a chunk's saved record is, given its region file and the read of the record from the
  /// game's storage. The storage opens the region file for writing and pads a file cut short in its
  /// offset table with zeros when it closes it, which would show every chunk the table lost as one
  /// never saved. So a damaged header is answered without the read, and the file is not touched.
  static ChunkRecord recordOf(
      Path regionFile, int cx, int cz, Supplier<Optional<CompoundTag>> onDisk) {
    OptionalInt entry = headerEntry(regionFile, cx, cz);

    if (entry.isEmpty()) {
      return ChunkRecord.UNREADABLE;
    }

    return classify(onDisk, entry.getAsInt());
  }

  /// What a saved record is, given what the storage returned and the chunk's entry in its region
  /// file's offset table. The storage returns nothing both for a chunk that was never saved and for
  /// a record it cannot read: one allocated but with no stream, a truncated header or stream, a bad
  /// stream version, or a missing `.mcc` file. Only a zero entry means no record, so any other
  /// entry with nothing read is a record that does not decode.
  static ChunkRecord classify(Supplier<Optional<CompoundTag>> onDisk, int headerEntry) {
    Optional<CompoundTag> record = onDisk.get();

    if (record.isEmpty()) {
      return headerEntry == 0 ? ChunkRecord.ABSENT : ChunkRecord.UNREADABLE;
    }

    if (!record.get().contains(STATUS, Tag.TAG_STRING)) {
      return ChunkRecord.UNREADABLE;
    }

    String status = record.get().getString(STATUS);
    return status.equals(FULL) ? ChunkRecord.FULL : ChunkRecord.BELOW_FULL;
  }

  /// The chunk's 4-byte entry in the offset table at the start of its region file, read without
  /// opening the file for writing; zero when the file does not exist or is empty. When the file has
  /// a measured length inside the table, no entry is returned. Operational inspection failures fail
  /// the snapshot instead of supplying an invented table entry.
  static OptionalInt headerEntry(Path regionFile, int cx, int cz) {
    try {
      BasicFileAttributes attributes;
      try {
        attributes = Files.readAttributes(regionFile, BasicFileAttributes.class);
      } catch (NoSuchFileException absent) {
        return OptionalInt.of(0);
      }

      if (!attributes.isRegularFile()) {
        throw new IOException("A region path is not a regular file: " + regionFile);
      }

      int at = ((cx & REGION_MASK) + (cz & REGION_MASK) * REGION_CHUNKS) * Integer.BYTES;
      try (FileChannel file = FileChannel.open(regionFile, StandardOpenOption.READ)) {
        long size = file.size();
        if (size == 0) {
          return OptionalInt.of(0);
        }
        if (size < OFFSET_TABLE_BYTES) {
          return OptionalInt.empty();
        }

        ByteBuffer entry = ByteBuffer.allocate(Integer.BYTES);
        while (entry.hasRemaining()) {
          if (file.read(entry, at + entry.position()) < 0) {
            throw new EOFException("A measured complete region header ended while being read");
          }
        }

        return OptionalInt.of(entry.flip().getInt());
      }
    } catch (IOException e) {
      throw new UncheckedIOException("A region file header could not be read", e);
    }
  }

  /// Gives the cells of a chunk to the first consumer and then its biomes to the second, or returns
  /// false when the saved record does not decode, on the server thread. Both come from one copy of
  /// the chunk: the game's own when it holds the chunk, and its saved record otherwise.
  boolean readChunk(
      ServerLevel level, int cx, int cz, Consumer<Content> cells, Consumer<String> biomes) {
    Optional<LevelChunk> held = held(level, cx, cz);
    if (held.isPresent()) {
      readHeld(level, held.get(), cells);
      readHeldBiomes(level, held.get(), biomes);
      return true;
    }

    return recordOnDisk(level, cx, cz)
        .map(record ->
            saved.read(
                new SavedChunk.ReadInput(
                    record,
                    level.getMinSection(),
                    level.getMaxSection(),
                    cx,
                    cz,
                    cells,
                    biomes,
                    level.registryAccess().registryOrThrow(Registries.BIOME))))
        .orElse(false);
  }

  /// The chunk as the game keeps it in memory: the one it reports as loaded, or else a full chunk
  /// it no longer reports as loaded and has not unloaded. Its cells are the newest there are,
  /// whatever its record on disk holds.
  Optional<LevelChunk> held(ServerLevel level, int cx, int cz) {
    return Optional.ofNullable(level.getChunkSource().getChunkNow(cx, cz))
        .or(() -> unsaved.chunk(level, cx, cz));
  }

  private static Optional<LevelChunk> unsavedInGame(ServerLevel level, int cx, int cz) {
    var map = (ChunkMapAccessor) level.getChunkSource().chunkMap;
    return unsaved(
        map.assemblySyncUpdating(), map.assemblySyncPendingUnloads(), ChunkPos.asLong(cx, cz));
  }

  /// The copy in memory of a chunk whose holder the game still keeps although no ticket holds the
  /// chunk at full status: in the game's map of holders until the chunk is unloaded, and then in
  /// the holders whose unload is queued until the queue runs the save. The game offers the copy as
  /// "the chunk to save", the one it writes to the storage.
  ///
  /// Only a [LevelChunk] counts. The game sets the chunk to save to the level chunk when it
  /// promotes a chunk to a full one, just after it loads the chunk's block entities, and until then
  /// it is the `ImposterProtoChunk` that reading a record gives, which holds no block entities. A
  /// chunk the game loaded below full status and never promoted, such as one in the ring around the
  /// loaded area, is therefore read from its record, which holds the same cells and the block
  /// entities.
  static Optional<LevelChunk> unsaved(
      Long2ObjectLinkedOpenHashMap<ChunkHolder> updating,
      Long2ObjectLinkedOpenHashMap<ChunkHolder> pending,
      long pos) {
    return Optional.ofNullable(updating.get(pos))
        .or(() -> Optional.ofNullable(pending.get(pos)))
        .map(ChunkHolder::getChunkToSave)
        .filter(save -> save.isDone() && !save.isCompletedExceptionally())
        .map(save -> save.getNow(null))
        .filter(LevelChunk.class::isInstance)
        .map(LevelChunk.class::cast);
  }

  /// The saved record, brought to the game's current data version, or nothing when there is none. A
  /// malformed record comes back as one with no status, which no caller treats as full and which
  /// holds no sections to decode. An operational storage failure fails the request.
  private Optional<CompoundTag> recordOnDisk(ServerLevel level, int cx, int cz) {
    Path region = regionFile(level, cx, cz);
    try {
      Files.readAttributes(region, BasicFileAttributes.class);
    } catch (NoSuchFileException absent) {
      return Optional.empty();
    } catch (IOException failure) {
      throw new UncheckedIOException("A region file could not be inspected", failure);
    }

    Optional<CompoundTag> record =
        savedRecord(level.getChunkSource().chunkMap.read(new ChunkPos(cx, cz)));
    return record.map(tag -> upgraded(level, tag));
  }

  /// Resolves the game's storage read, accepting only failures identified at its decode boundary as
  /// damaged content. Every other failed read retains its cause and fails the request.
  static Optional<CompoundTag> savedRecord(CompletableFuture<Optional<CompoundTag>> read) {
    try {
      return read.join();
    } catch (CompletionException e) {
      if (!(e.getCause() instanceof SavedRecordDecoding.MalformedRecord)
          || e.getCause().getSuppressed().length != 0) {
        throw new IllegalStateException("A saved chunk could not be read", e);
      }

      LOG.warn("A saved chunk could not be read", e.getCause());
      return Optional.of(new CompoundTag());
    }
  }

  /// A record saved by an older game brought up to date, which the game does on every load.
  private CompoundTag upgraded(ServerLevel level, CompoundTag record) {
    int current = SharedConstants.getCurrentVersion().getDataVersion().getVersion();
    if (ChunkStorage.getVersion(record) >= current) {
      return record;
    }
    return level
        .getChunkSource()
        .chunkMap
        .upgradeChunkTag(
            level.dimension(),
            () -> server.overworld().getDataStorage(),
            record,
            level.getChunkSource().getGenerator().getTypeNameForDataFixer());
  }

  /// The region file that holds a chunk, which exists or not whatever is asked of it.
  private Path regionFile(ServerLevel level, int cx, int cz) {
    Path root = server.getWorldPath(LevelResource.ROOT);
    Path folder = DimensionType.getStorageFolder(level.dimension(), root);

    String name = "r." + (cx >> REGION_SHIFT) + "." + (cz >> REGION_SHIFT) + ".mca";
    return folder.resolve("region").resolve(name);
  }

  /// Gives the cells of a chunk the game holds: y from the lowest layer up, in each layer z and
  /// then x ascending.
  private void readHeld(ServerLevel level, LevelChunk chunk, Consumer<Content> cells) {
    var cache = new HashMap<BlockState, Content>();
    var at = new BlockPos.MutableBlockPos();
    for (int y = level.getMinBuildHeight(); y < level.getMaxBuildHeight(); y++) {
      for (int z = 0; z < SECTION; z++) {
        for (int x = 0; x < SECTION; x++) {
          at.set(chunk.getPos().getBlockX(x), y, chunk.getPos().getBlockZ(z));
          BlockState state = chunk.getBlockState(at);
          cells.accept(CellContents.of(state, cache, () -> heldData(chunk, at)));
        }
      }
    }
  }

  /// Gives the biome of each biome cell of a chunk the game holds: a block of 4 by 4 by 4 cells,
  /// from the lowest layer up, in each layer z and then x ascending.
  private void readHeldBiomes(ServerLevel level, LevelChunk chunk, Consumer<String> biomes) {
    int lowest = QuartPos.fromBlock(level.getMinBuildHeight());
    int layers = QuartPos.fromBlock(level.getMaxBuildHeight() - level.getMinBuildHeight());
    int baseX = QuartPos.fromBlock(chunk.getPos().getMinBlockX());
    int baseZ = QuartPos.fromBlock(chunk.getPos().getMinBlockZ());
    for (int y = 0; y < layers; y++) {
      for (int z = 0; z < BIOME_SIDE; z++) {
        for (int x = 0; x < BIOME_SIDE; x++) {
          biomes.accept(BiomeIds.of(chunk.getNoiseBiome(baseX + x, lowest + y, baseZ + z)));
        }
      }
    }
  }

  /// The data of the block entity the game holds at a position, without its metadata, or an empty
  /// compound when it holds none yet.
  static CompoundTag heldData(LevelChunk chunk, BlockPos at) {
    BlockEntity entity = chunk.getBlockEntity(at);
    return entity == null ? new CompoundTag() : entity.saveWithoutMetadata();
  }
}
