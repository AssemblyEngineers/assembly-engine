package org.assemblyengine.sync.mod.v1_20_1;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.assemblyengine.sync.core.game.HeldDropRefused;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;

/// Reads and writes the cells of chunks the game holds, for the transaction executor.
///
/// A write goes through the game's own `setBlock` with the flags that notify neighbors and clients
/// and never suppress shape updates; a block entity's data is loaded after the block is set, as the
/// game loads it for a block placed in the world. Every method MUST run on the server thread, for a
/// cell in a chunk that is loaded.
///
/// While a write runs, every other cell the game is about to set in the same level and on the same
/// thread is reported to the write's caller, the first time, with what it holds then, so the core
/// fences its chunk before it changes, whether or not the write then returns. The written cell is
/// reported in the same way when the game sets it again after the write set it. The game sets every
/// block through `Level.setBlock`, a neighbor a shape update removes, a block that pops when the
/// one beside it changes and lava that turns to obsidian beside water among them, and a mixin
/// reports each call to [#settingBlock]. A cell whose chunk the game does not hold is not reported:
/// the executor holds every chunk of a unit's reach, and nothing outside it is a collateral cell.
///
/// A write that holds drops keeps every item entity the game would add during it out of the level
/// and remembers it ([#keepsOut]), until [#releaseHeld] adds them or [#discardHeld] forgets them.
/// Held, an item cannot merge into another stack or be picked up, which is what lets a transaction
/// that fails leave none behind.
final class CellAccess {
  private final Map<BlockState, Content> plain = new HashMap<>();
  // The write that is running. Only the server thread sets it. Another thread may read a stale
  // value, which [Write#covers] then refuses, because the thread is not the write's.
  private Running running = new Running(Optional.empty());
  // The item entities writes with [ItemDrops#HOLD] kept out of each level, in the order the game
  // would have added them. Only the server thread reads or changes it.
  private final Map<ServerLevel, List<ItemEntity>> held = new HashMap<>();

  /// The current write, if one is running.
  private record Running(Optional<Write> write) {}

  /// The inputs the game needs to write one cell.
  record WriteInput(
      ServerLevel level,
      BlockPos at,
      Content content,
      ItemDrops drops,
      BiConsumer<Position, Content> changing) {}

  /// A write the game is carrying out: where, in which level and thread, who hears of each other
  /// cell it is about to set, and the cells reported so far. It is mutable because the game's first
  /// setting of the write's own cell is the write itself, and only a later one is the game's.
  private static final class Write {
    private final ServerLevel level;
    private final BlockPos at;
    private final ItemDrops drops;
    private final Thread thread;
    private final BiConsumer<Position, Content> changing;
    private final Set<BlockPos> reported = new HashSet<>();
    private boolean begun;

    /// Begins a write on the thread that carries it out.
    Write(ServerLevel level, BlockPos at, ItemDrops drops, BiConsumer<Position, Content> changing) {
      this.level = level;
      this.at = at;
      this.drops = drops;
      this.thread = Thread.currentThread();
      this.changing = changing;
    }

    /// Whether the game's current call belongs to this write. A level and a thread are each one
    /// object, so being the same is being equal.
    boolean covers(Level other) {
      return level.equals(other) && thread.equals(Thread.currentThread());
    }

    /// Whether the game setting a cell is the write setting its own cell, which happens once, in
    /// the first setting of that cell.
    boolean isItself(BlockPos cell) {
      if (begun || !cell.equals(at)) {
        return false;
      }
      begun = true;
      return true;
    }
  }

  /// The game's position of a cell. The core refuses a cell outside the chunk coordinates, so the
  /// coordinates fit in an int.
  static BlockPos blockPos(Position cell) {
    return new BlockPos(
        Math.toIntExact(cell.x()), Math.toIntExact(cell.y()), Math.toIntExact(cell.z()));
  }

  private static Position position(BlockPos at) {
    return new Position(at.getX(), at.getY(), at.getZ());
  }

  /// The content of a cell as the game holds it now.
  Content read(ServerLevel level, BlockPos at) {
    LevelChunk chunk = loaded(level, at);
    return CellContents.of(chunk.getBlockState(at), plain, () -> ChunkStore.heldData(chunk, at));
  }

  /// Whether the block state in `dependent` has `support` as its support, as the registry dump
  /// reads it, and the game would remove it were `support` to hold `content`, every other cell as
  /// the game holds it. The game's `canSurvive` decides, asked of a reader in which only `support`
  /// differs, so nothing is set. Both cells' chunks MUST be loaded.
  static boolean losesSupport(
      ServerLevel level, BlockPos dependent, BlockPos support, Content content) {
    BlockState state = loaded(level, dependent).getBlockState(dependent);
    loaded(level, support);
    boolean supported =
        SupportTrait.supportOf(state)
            .map(toward -> dependent.relative(Direction.valueOf(toward.name())).equals(support))
            .orElse(false);
    return supported
        && !state.canSurvive(
            new OneCellChanged(level, support, CellContents.stateOf(content)), dependent);
  }

  /// Writes a cell and gives `changing` every other cell the game is about to set in the same call,
  /// once, before it first sets it, with what it holds then, and the written cell, once, when the
  /// game is about to set it again. When the replaced block must not drop items, its block entity
  /// goes first, so a container spills nothing (the journal holds its contents), and
  /// [#dropsSuppressed] keeps any block the game removes in turn from dropping. The flag that
  /// suppresses drops could not: the game clears it from the flags it passes on to the neighbors.
  void write(WriteInput input) {
    ServerLevel level = input.level();
    BlockPos at = input.at();
    Content content = input.content();
    ItemDrops drops = input.drops();
    BiConsumer<Position, Content> changing = input.changing();

    loaded(level, at);
    BlockState state = CellContents.stateOf(content);

    if (drops == ItemDrops.SUPPRESS) {
      level.removeBlockEntity(at);
    }

    running = new Running(Optional.of(new Write(level, at, drops, changing)));

    try {
      level.setBlock(at, state, Block.UPDATE_ALL);
      content.optionalPayload().ifPresent(payload -> loadData(level, at, state, payload));
    } finally {
      running = new Running(Optional.empty());
    }
  }

  /// The game is about to set a cell. When the running write is setting it, and it is not the write
  /// setting its own cell, it is reported with what it holds, the first time only. So the write's
  /// own cell is reported when the game sets it again in the same call, as it turns lava written
  /// beside water to obsidian.
  void settingBlock(Level level, BlockPos at) {
    Optional<Write> current = running.write();

    if (current.isEmpty() || !current.get().covers(level)) {
      return;
    }

    Write write = current.get();
    if (write.isItself(at)) {
      return;
    }

    if (write.reported.contains(at) || level.isOutsideBuildHeight(at)) {
      return;
    }

    if (level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) != null) {
      BlockPos cell = at.immutable();
      write.reported.add(cell);
      write.changing.accept(position(cell), read(write.level, cell));
    }
  }

  /// Whether the game must not add an item entity to a level now: a write that suppresses drops is
  /// running there.
  boolean dropsSuppressed(Level level) {
    return running
        .write()
        .map(write -> write.drops == ItemDrops.SUPPRESS && write.covers(level))
        .orElse(false);
  }

  /// Whether the game must not add an item entity to a level now. A write that suppresses drops
  /// keeps every one out. A write that holds them keeps them out too and remembers the entity, to
  /// add it once the transaction is done or never.
  boolean keepsOut(Level level, ItemEntity item) {
    if (dropsSuppressed(level)) {
      return true;
    }

    Optional<Write> current = running.write();
    if (current.isPresent()
        && current.get().drops == ItemDrops.HOLD
        && current.get().covers(level)) {
      held.computeIfAbsent(current.get().level, ignored -> new ArrayList<>()).add(item);
      return true;
    }

    return false;
  }

  /// The chunk of each item entity kept out of a level, in the order the game would have added
  /// them.
  List<ChunkPos> heldChunks(ServerLevel level) {
    var chunks = new ArrayList<ChunkPos>();
    for (ItemEntity item : held.getOrDefault(level, List.of())) {
      var chunk = item.chunkPosition();
      chunks.add(new ChunkPos(chunk.x, chunk.z));
    }
    return List.copyOf(chunks);
  }

  /// Adds the first `count` item entities kept out of a level, in the order the game would have
  /// added them, and goes on keeping the rest.
  void releaseHeld(ServerLevel level, int count) {
    List<ItemEntity> items = held.get(level);
    if (items == null) {
      return;
    }
    List<ItemEntity> added = items.subList(0, count);
    for (int i = 0; i < added.size(); i++) {
      // A duplicate UUID can belong to another entity, so a refusal cannot confirm this handoff.
      if (!level.addFreshEntity(added.get(i))) {
        throw new HeldDropRefused(i);
      }
    }
    added.clear();

    if (items.isEmpty()) {
      held.remove(level);
    }
  }

  /// Forgets the item entities kept out of a level.
  void discardHeld(ServerLevel level) {
    held.remove(level);
  }

  /// Gives the block entity of a cell the data of a payload and tells the clients.
  private static void loadData(ServerLevel level, BlockPos at, BlockState state, String payload) {
    BlockEntity entity = level.getBlockEntity(at);
    if (entity == null) {
      throw new IllegalStateException("a block with a payload has no block entity");
    }

    entity.load(Payloads.decode(payload));
    entity.setChanged();
    level.sendBlockUpdated(at, state, state, Block.UPDATE_CLIENTS);
  }

  /// The chunk of a cell, which the executor keeps loaded.
  private static LevelChunk loaded(ServerLevel level, BlockPos at) {
    LevelChunk chunk = level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4);
    if (chunk == null) {
      throw new IllegalStateException("the chunk of a cell is not loaded");
    }
    return chunk;
  }
}
