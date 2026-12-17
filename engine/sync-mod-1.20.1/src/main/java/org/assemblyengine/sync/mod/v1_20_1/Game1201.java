package org.assemblyengine.sync.mod.v1_20_1;

import it.unimi.dsi.fastutil.longs.LongSet;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.assemblyengine.sync.core.game.ChunkRecord;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.core.game.GameSettings;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// The sync mod's binding to Minecraft 1.20.1, which runs on Java 17, over a running dedicated
/// server.
public final class Game1201 implements GameAccess {
  /// The game version this binding is built against.
  static final String GAME_VERSION = "1.20.1";

  /// Where the journal lives, in the world's own directory, so that a copy of the world carries it.
  private static final String JOURNAL_DIRECTORY = "assembly-sync";

  private final MinecraftServer server;
  private final String modVersion;
  private final Map<String, String> mods;
  private final ChunkStore chunks;
  private final CellAccess cells = new CellAccess();
  private final Tickets tickets;
  private final Relocation relocation = new Relocation();
  private final Queue<Runnable> nextTick = new ConcurrentLinkedQueue<>();

  /// Binds to a server.
  ///
  /// @param modVersion the sync mod's own version
  /// @param mods every loaded mod by id with its version, for the registry dump
  public Game1201(MinecraftServer server, String modVersion, Map<String, String> mods) {
    this.server = server;
    this.modVersion = modVersion;
    this.mods = Map.copyOf(mods);
    this.chunks = new ChunkStore(server);
    this.tickets = new Tickets(chunks);
  }

  @Override
  public String gameVersion() {
    return GAME_VERSION;
  }

  @Override
  public String modVersion() {
    return modVersion;
  }

  @Override
  public <T> T onServerThread(Supplier<T> task) {
    if (server.isSameThread()) {
      return task.get();
    }
    try {
      return server.submit(task).join();
    } catch (CompletionException e) {
      throw new IllegalStateException(
          "a task on the server thread failed: " + e.getCause(), e.getCause());
    }
  }

  @Override
  public long gameTime() {
    return server.overworld().getGameTime();
  }

  @Override
  public List<Info.Dimension> dimensions() {
    var dimensions = new ArrayList<Info.Dimension>();
    for (ServerLevel level : server.getAllLevels()) {
      dimensions.add(
          new Info.Dimension(
              level.dimension().location().toString(),
              level.getMinBuildHeight(),
              level.getHeight()));
    }
    // The core orders them by id.
    return dimensions;
  }

  @Override
  public GameSettings settings() {
    var forceloaded = new LinkedHashMap<String, List<ChunkPos>>();
    boolean saving = true;
    for (ServerLevel level : server.getAllLevels()) {
      LongSet forced = level.getForcedChunks();
      if (!forced.isEmpty()) {
        var chunksOfLevel = new ArrayList<ChunkPos>();
        for (long packed : forced) {
          chunksOfLevel.add(new ChunkPos(ChunkStore.packedX(packed), ChunkStore.packedZ(packed)));
        }
        forceloaded.put(level.dimension().location().toString(), chunksOfLevel);
      }
      // `save-off` stops every level from saving, so one that does not save is the state of all.
      saving &= !level.noSave();
    }

    GameRules rules = server.getGameRules();
    return new GameSettings(
        rules.getInt(GameRules.RULE_RANDOMTICKING),
        rules.getBoolean(GameRules.RULE_DOBLOCKDROPS),
        forceloaded,
        saving);
  }

  @Override
  public Registry registry() {
    return BlockDump.of(
        GAME_VERSION, mods, server.registryAccess().lookupOrThrow(Registries.BIOME));
  }

  @Override
  public ChunkRecord recordOf(String dimension, ChunkPos chunk) {
    return chunks.recordOf(levelOf(dimension), chunk.cx(), chunk.cz());
  }

  @Override
  public boolean readChunk(
      String dimension, ChunkPos chunk, Consumer<Content> cells, Consumer<String> biomes) {
    return chunks.readChunk(levelOf(dimension), chunk.cx(), chunk.cz(), cells, biomes);
  }

  @Override
  public void afterTick(Runnable task) {
    nextTick.add(task);
  }

  /// Hands the tasks queued so far to the server's own task queue, which runs them once the tick
  /// that is starting is done, so no task runs in the tick that queued it. The server runs a task
  /// that fails by logging it, so one cannot stop the server.
  void tickStarting() {
    for (int waiting = nextTick.size(); waiting > 0; waiting--) {
      Runnable task = nextTick.poll();
      if (task != null) {
        server.tell(new TickTask(server.getTickCount(), task));
      }
    }
  }

  @Override
  public long monotonicNanos() {
    return System.nanoTime();
  }

  @Override
  public Path journalDirectory() {
    return server.getWorldPath(LevelResource.ROOT).resolve(JOURNAL_DIRECTORY);
  }

  @Override
  public Content readCell(String dimension, Position at) {
    return cells.read(levelOf(dimension), CellAccess.blockPos(at));
  }

  @Override
  public void writeCell(
      String dimension,
      Position at,
      Content content,
      ItemDrops drops,
      BiConsumer<Position, Content> changing) {
    cells.write(
        new CellAccess.WriteInput(
            levelOf(dimension), CellAccess.blockPos(at), content, drops, changing));
  }

  @Override
  public boolean losesSupport(
      String dimension, Position dependent, Position support, Content content) {
    return CellAccess.losesSupport(
        levelOf(dimension), CellAccess.blockPos(dependent), CellAccess.blockPos(support), content);
  }

  /// The game is about to set a cell of a level, which a write may have to report.
  void settingBlock(Level level, BlockPos at) {
    cells.settingBlock(level, at);
  }

  /// Whether a write that suppresses or holds drops is running in a level, which then must not add
  /// the item entity.
  boolean keepsOut(Level level, ItemEntity item) {
    return cells.keepsOut(level, item);
  }

  @Override
  public List<ChunkPos> heldDropChunks(String dimension) {
    return cells.heldChunks(levelOf(dimension));
  }

  @Override
  public void releaseHeldDrops(String dimension, int count) {
    cells.releaseHeld(levelOf(dimension), count);
  }

  @Override
  public void discardHeldDrops(String dimension) {
    cells.discardHeld(levelOf(dimension));
  }

  @Override
  public void retain(String dimension, ChunkPos chunk) {
    tickets.retain(levelOf(dimension), chunk.cx(), chunk.cz());
  }

  @Override
  public void release(String dimension, ChunkPos chunk) {
    tickets.release(levelOf(dimension), chunk.cx(), chunk.cz());
  }

  @Override
  public boolean entitiesLoaded(String dimension, ChunkPos chunk) {
    return tickets.entitiesLoaded(levelOf(dimension), chunk.cx(), chunk.cz());
  }

  @Override
  public Optional<Position> relocateEntities(String dimension, List<Position> positions) {
    return relocation.relocate(levelOf(dimension), positions);
  }

  @Override
  public void shutDown() {
    server.halt(false);
  }

  /// The level of a dimension the core named, which is one the server has.
  private ServerLevel levelOf(String dimension) {
    ResourceLocation id = ResourceLocation.tryParse(dimension);
    ServerLevel level =
        id == null ? null : server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
    if (level == null) {
      throw new IllegalStateException("the server has no dimension " + dimension);
    }
    return level;
  }
}
