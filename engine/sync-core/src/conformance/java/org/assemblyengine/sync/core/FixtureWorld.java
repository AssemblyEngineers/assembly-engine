package org.assemblyengine.sync.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.GameSettings;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// The server every case of `engine/conformance/fixtures/sync-protocol` is answered by: the one
/// whose info is the `info` case, whose registry is the `registry` case and whose chunks are those
/// of the `snapshot` case. It can also break one invariant, for the cases answered 500, and take a
/// neighbor of the origin chunk away, for the transaction case about a chunk that is not safe.
///
/// No tick ever runs on it, so a transaction it accepts stays `queued`, as the
/// `transaction-accepted` case shows; the cells of the world are not modeled.
class FixtureWorld implements GameAccess {
  /// The invariant a case breaks, or none.
  enum Fault {
    NONE,
    SETTINGS,
    REGISTRY,
    CHUNK,
    STORAGE,
    DIMENSIONS
  }

  /// The classified records and cells supplied around the origin.
  enum Terrain {
    /// Every chunk around the origin is full.
    READY,
    /// The chunk at `[1, 1]` has no saved record, so the origin chunk is not safe.
    UNREADY_NEIGHBOR,
    /// The origin and its neighbors are full, with bedrock in every origin cell.
    FULL_BEDROCK,
    /// The origin is full and one neighbor has a record below full status.
    BELOW_FULL_NEIGHBOR,
    /// The origin has a record that cannot be read.
    UNREADABLE_ORIGIN
  }

  private static final String OVERWORLD = "minecraft:overworld";
  private static final long TICK = 1_728_000;
  private static final int OVERWORLD_MIN_Y = -64;
  private static final int OVERWORLD_HEIGHT = 384;
  private static final int OVERWORLD_BIOME_CELLS = 4 * OVERWORLD_HEIGHT;
  // The chunk coordinates, in x and in z, of a chunk in the scratch box.
  private static final int SCRATCH_CHUNK = -1844;

  private final Registry registry;
  private final Fault fault;
  private final Terrain terrain;
  private final Path journal;

  FixtureWorld(Registry registry, Fault fault, Terrain terrain, Path journal) {
    this.registry = registry;
    this.fault = fault;
    this.terrain = terrain;
    this.journal = journal;
  }

  @Override
  public String gameVersion() {
    return "1.20.1";
  }

  @Override
  public String modVersion() {
    return "0.1.0";
  }

  @Override
  public <T> T onServerThread(Supplier<T> task) {
    return task.get();
  }

  @Override
  public long gameTime() {
    return TICK;
  }

  @Override
  public List<Info.Dimension> dimensions() {
    if (fault == Fault.DIMENSIONS) {
      throw new IllegalStateException("The dimension registry holds a dimension with no height.");
    }
    return List.of(
        new Info.Dimension(OVERWORLD, OVERWORLD_MIN_Y, OVERWORLD_HEIGHT),
        new Info.Dimension("minecraft:the_nether", 0, 256),
        new Info.Dimension("minecraft:the_end", 0, 256));
  }

  @Override
  public GameSettings settings() {
    if (fault == Fault.SETTINGS) {
      throw new IllegalStateException("the settings could not be read");
    }
    var forceloaded =
        Map.of(OVERWORLD, List.of(new ChunkPos(0, 1), new ChunkPos(0, 0), new ChunkPos(1, 0)));
    return new GameSettings(3, true, forceloaded, true);
  }

  @Override
  public Registry registry() {
    if (fault == Fault.REGISTRY) {
      throw new IllegalStateException("a block declares a property with no values");
    }
    return registry;
  }

  /// The chunks around the origin are full, the chunk after them has no record and the last one
  /// cannot be read: so chunk `[0, 0]` is `ok`, `[1, 0]` is `unsafe`, `[2, 0]` is `ungenerated` and
  /// `[3, 0]` is `unreadable`. The chunks around `[-1844, -1844]`, which holds the cell of
  /// `transaction-fidelity-accepted` in the scratch box, are full too, so that chunk is `ok`. A
  /// terrain selection can change the origin's classification or a neighbor's.
  @Override
  public ChunkRecord recordOf(String dimension, ChunkPos chunk) {
    checkChunkAccess();
    return switch (terrain) {
      case UNREADABLE_ORIGIN ->
          chunk.equals(new ChunkPos(0, 0)) ? ChunkRecord.UNREADABLE : savedRecord(chunk);
      case BELOW_FULL_NEIGHBOR ->
          chunk.equals(new ChunkPos(1, 1)) ? ChunkRecord.BELOW_FULL : savedRecord(chunk);
      case UNREADY_NEIGHBOR ->
          chunk.equals(new ChunkPos(1, 1)) ? ChunkRecord.ABSENT : savedRecord(chunk);
      case READY, FULL_BEDROCK -> savedRecord(chunk);
    };
  }

  private void checkChunkAccess() {
    if (fault == Fault.STORAGE) {
      throw new IllegalStateException(
          "snapshot storage failed", new IOException("device I/O failure"));
    }
    if (fault == Fault.CHUNK) {
      throw new IllegalStateException("a chunk section holds a state the registry does not list");
    }
  }

  private static ChunkRecord savedRecord(ChunkPos chunk) {
    if (chunk.cx() == 3 && chunk.cz() == 0) {
      return ChunkRecord.UNREADABLE;
    }
    boolean full = isAround(chunk, 0) || isAround(chunk, SCRATCH_CHUNK);
    return full ? ChunkRecord.FULL : ChunkRecord.ABSENT;
  }

  /// Whether a chunk is the one at `[at, at]` or one of its eight neighbors.
  private static boolean isAround(ChunkPos chunk, int at) {
    return Math.abs(chunk.cx() - at) <= 1 && Math.abs(chunk.cz() - at) <= 1;
  }

  /// Bedrock for the lowest layer, stone for 63 more, one chest and air above, as the `snapshot`
  /// case lists them: 256, 16,128, 1 and 81,919 cells, or bedrock throughout for full-bedrock
  /// terrain. The 1,536 biome cells of the overworld are plains.
  @Override
  public boolean readChunk(
      String dimension, ChunkPos chunk, Consumer<Content> cells, Consumer<String> biomes) {
    var bedrock = new Content.Plain("minecraft:bedrock", Map.of());
    if (terrain == Terrain.FULL_BEDROCK) {
      emit(cells, bedrock, 98_304);
      emitBiomes(biomes);
      return true;
    }

    var stone = new Content.Plain("minecraft:stone", Map.of());
    var chest =
        new Content.WithPayload(
            "minecraft:chest",
            Map.of("facing", "north", "type", "single", "waterlogged", "false"),
            "CgAACQAFSXRlbXMAAAAAAAA=");
    var air = new Content.Plain("minecraft:air", Map.of());

    emit(cells, bedrock, 256);
    emit(cells, stone, 16_128);
    emit(cells, chest, 1);
    emit(cells, air, 81_919);
    emitBiomes(biomes);
    return true;
  }

  private static void emit(Consumer<Content> cells, Content content, int count) {
    for (int i = 0; i < count; i++) {
      cells.accept(content);
    }
  }

  private static void emitBiomes(Consumer<String> biomes) {
    for (int i = 0; i < OVERWORLD_BIOME_CELLS; i++) {
      biomes.accept("minecraft:plains");
    }
  }

  @Override
  public void afterTick(Runnable task) {
    // No tick ever runs here: an accepted transaction stays queued.
  }

  @Override
  public long monotonicNanos() {
    return 0;
  }

  @Override
  public Path journalDirectory() {
    return journal;
  }

  @Override
  public Content readCell(String dimension, Position at) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void writeCell(
      String dimension,
      Position at,
      Content content,
      ItemDrops drops,
      BiConsumer<Position, Content> changing) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public List<ChunkPos> heldDropChunks(String dimension) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void releaseHeldDrops(String dimension, int count) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void discardHeldDrops(String dimension) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public boolean losesSupport(
      String dimension, Position dependent, Position support, Content content) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void retain(String dimension, ChunkPos chunk) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void release(String dimension, ChunkPos chunk) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public boolean entitiesLoaded(String dimension, ChunkPos chunk) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public Optional<Position> relocateEntities(String dimension, List<Position> cells) {
    throw new IllegalStateException("the fixture world models no cells");
  }

  @Override
  public void shutDown() {
    throw new IllegalStateException("the fixture world never stops");
  }
}
