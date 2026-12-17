package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.LanternBlock;
import net.minecraft.world.level.block.LeverBlock;
import net.minecraft.world.level.block.WallTorchBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.AttachFace;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.assemblyengine.sync.core.game.HeldDropRefused;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Pins what a write reports of the cells the game changes in turn, a write the game throws from
/// included, and of its own cell when the game sets it again, and when it keeps the game from
/// dropping items, and what it answers of a block whose support a write would change.
///
/// The level stands in for the game's: each `setBlock` first tells the hooks, as the mixin at the
/// head of `Level.setBlock` does, and when a cell becomes air, the blocks that stood on it react in
/// the same call, as the game's shape updates make them: each is set to what the test gives,
/// dropping its item first unless the hooks suppress drops, as the mixin on
/// `ServerLevel.addFreshEntity` does. The mixins themselves run only in a server, so this test does
/// not reach them.
class CellAccessTest {
  // The game's blocks exist only once it is bootstrapped, so that comes before the constants.
  static {
    GameBootstrap.run();
  }

  static final BlockState AIR = Blocks.AIR.defaultBlockState();
  static final BlockState STONE = Blocks.STONE.defaultBlockState();
  static final BlockState LEVER =
      Blocks.LEVER.defaultBlockState().setValue(LeverBlock.FACE, AttachFace.FLOOR);
  static final BlockState DOOR_LOWER = Blocks.OAK_DOOR.defaultBlockState();
  static final BlockState DOOR_UPPER = DOOR_LOWER.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
  static final BlockState TORCH_SOUTH =
      Blocks.WALL_TORCH.defaultBlockState().setValue(WallTorchBlock.FACING, Direction.SOUTH);
  static final BlockState LAVA = Blocks.LAVA.defaultBlockState();
  static final BlockState WATER = Blocks.WATER.defaultBlockState();
  static final BlockState OBSIDIAN = Blocks.OBSIDIAN.defaultBlockState();

  /// One chunk's worth of block states for every chunk, by position, air elsewhere. The test makes
  /// it without a constructor, so a factory sets the field.
  static final class StateChunk extends LevelChunk {
    Map<BlockPos, BlockState> states;

    StateChunk() {
      super(null, (ChunkPos) null);
    }

    @Override
    public BlockState getBlockState(BlockPos at) {
      return states.getOrDefault(at, AIR);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos at) {
      return null;
    }
  }

  /// A chunk source that holds the chunks it is given, and no other.
  static final class HeldChunks extends ServerChunkCache {
    StateChunk chunk;
    Set<ChunkPos> held;

    HeldChunks() {
      super(null, null, null, null, null, null, 0, 0, false, null, null, null);
    }

    @Override
    public LevelChunk getChunkNow(int x, int z) {
      return held.contains(new ChunkPos(x, z)) ? chunk : null;
    }
  }

  /// What the game does to a cell when the cell it stands on becomes air: sets it to a block, and
  /// first drops the cell's item if `drops`.
  record Reaction(BlockPos at, BlockState becomes, boolean drops) {}

  /// The item entity the game drops for the block that stood at a cell. The test makes it without a
  /// constructor, so it only knows where it was dropped.
  static final class PoppedItem extends ItemEntity {
    BlockPos at;

    PoppedItem() {
      super(null, 0, 0, 0, ItemStack.EMPTY);
    }

    @Override
    public ChunkPos chunkPosition() {
      return new ChunkPos(at);
    }
  }

  /// A level whose blocks react when their support goes, as described above, and whose placed
  /// blocks can turn into others in the same call.
  static final class ReactingLevel extends ServerLevel {
    HeldChunks source;
    BiConsumer<Level, BlockPos> setting;
    BiPredicate<Level, ItemEntity> keepsOut;
    Predicate<Entity> acceptsEntity;
    Runnable meanwhile;
    Map<BlockPos, List<Reaction>> reactions;
    // What a block becomes once it is placed, set by the game in the same call, as the game's
    // `LiquidBlock.onPlace` turns lava beside water to obsidian.
    Map<BlockState, BlockState> placed;
    // The cells whose items entered the level, and the entities that did.
    List<BlockPos> dropped;
    List<Entity> added;
    // The cells whose block entity the write removed first.
    List<BlockPos> removed;

    ReactingLevel() {
      super(null, null, null, null, null, null, null, false, 0L, List.of(), false, null);
    }

    @Override
    public ServerChunkCache getChunkSource() {
      return source;
    }

    @Override
    public int getMinBuildHeight() {
      return -64;
    }

    @Override
    public int getHeight() {
      return 384;
    }

    @Override
    public void removeBlockEntity(BlockPos at) {
      removed.add(at.immutable());
    }

    @Override
    public boolean addFreshEntity(Entity entity) {
      if (!acceptsEntity.test(entity)) {
        return false;
      }
      added.add(entity);
      if (entity instanceof PoppedItem item) {
        dropped.add(item.at);
      }
      return true;
    }

    /// The game drops the item of the block at a cell: it asks the level to add the entity, which
    /// the mixin on `ServerLevel.addFreshEntity` may refuse, as the hooks decide.
    private void drop(BlockPos at) {
      PoppedItem item = TicketsTest.allocate(PoppedItem.class);
      item.at = at;
      if (!keepsOut.test(this, item)) {
        addFreshEntity(item);
      }
    }

    @Override
    public boolean setBlock(BlockPos at, BlockState state, int flags, int recursionLeft) {
      setting.accept(this, at);
      meanwhile.run();
      source.chunk.states.put(at.immutable(), state);
      BlockState becomes = placed.get(state);
      if (becomes != null) {
        setBlock(at, becomes, flags, recursionLeft - 1);
      }
      if (state.isAir()) {
        for (Reaction reaction : reactions.getOrDefault(at, List.of())) {
          if (reaction.drops()) {
            drop(reaction.at());
          }
          setBlock(reaction.at(), reaction.becomes(), flags, recursionLeft - 1);
        }
      }
      return true;
    }
  }

  /// A level that holds the given chunks and states, and tells the cell access what it sets.
  static ReactingLevel level(
      CellAccess cells, Set<ChunkPos> held, Map<BlockPos, BlockState> states) {
    return level(cells::settingBlock, cells::keepsOut, held, states);
  }

  /// A level that holds the given chunks and states, and tells the given hooks what it sets.
  static ReactingLevel level(
      BiConsumer<Level, BlockPos> setting,
      BiPredicate<Level, ItemEntity> keepsOut,
      Set<ChunkPos> held,
      Map<BlockPos, BlockState> states) {
    HeldChunks source = TicketsTest.allocate(HeldChunks.class);
    source.chunk = TicketsTest.allocate(StateChunk.class);
    source.chunk.states = new LinkedHashMap<>(states);
    source.held = held;

    ReactingLevel level = TicketsTest.allocate(ReactingLevel.class);
    level.source = source;
    level.setting = setting;
    level.keepsOut = keepsOut;
    level.acceptsEntity = ignored -> true;
    level.meanwhile = () -> {};

    level.reactions = new HashMap<>();
    level.placed = new HashMap<>();
    level.dropped = new ArrayList<>();
    level.added = new ArrayList<>();
    level.removed = new ArrayList<>();
    return level;
  }

  static Content content(BlockState state) {
    return CellContents.of(state, new HashMap<>(), CompoundTag::new);
  }

  private static Position position(int x, int y, int z) {
    return new Position(x, y, z);
  }

  /// A stone at (1,5,5) with an oak door on top and a wall torch on its south side. When the stone
  /// goes, the game removes the door's lower half, which drops the door, and that removal removes
  /// the upper half, which drops nothing; it removes the torch, which drops a torch.
  static ReactingLevel doorAndTorchOnStone(
      BiConsumer<Level, BlockPos> setting, BiPredicate<Level, ItemEntity> keepsOut) {
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(1, 5, 5), STONE);
    states.put(new BlockPos(1, 6, 5), DOOR_LOWER);
    states.put(new BlockPos(1, 7, 5), DOOR_UPPER);
    states.put(new BlockPos(1, 5, 6), TORCH_SOUTH);
    ReactingLevel level = level(setting, keepsOut, Set.of(new ChunkPos(0, 0)), states);
    level.reactions.put(
        new BlockPos(1, 5, 5),
        List.of(
            new Reaction(new BlockPos(1, 6, 5), AIR, true),
            new Reaction(new BlockPos(1, 5, 6), AIR, true)));
    level.reactions.put(
        new BlockPos(1, 6, 5), List.of(new Reaction(new BlockPos(1, 7, 5), AIR, false)));
    return level;
  }

  private static ReactingLevel doorAndTorchOnStone(CellAccess cells) {
    return doorAndTorchOnStone(cells::settingBlock, cells::keepsOut);
  }

  /// A cell a write reported, with what it held when the game was about to set it.
  record Reported(Position at, Content held) {}

  /// Writes a cell and returns the other cells the write reported, in order.
  private static List<Reported> write(
      CellAccess cells, ReactingLevel level, BlockPos at, BlockState state, ItemDrops drops) {
    var reported = new ArrayList<Reported>();
    cells.write(
        new CellAccess.WriteInput(
            level,
            at,
            content(state),
            drops,
            (cell, held) -> reported.add(new Reported(cell, held))));

    return reported;
  }

  /// Runs a task on a thread of its own and waits for it.
  private static void onAnotherThread(Runnable task) {
    Thread thread = new Thread(task, "not-the-server");
    thread.start();
    try {
      thread.join();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("the test was interrupted", e);
    }
  }

  /// A write reports each other cell the game sets, once, in the order the game first sets it, with
  /// what it holds before it changes; the written cell is not among them.
  @Test
  void aWriteReportsTheCellsTheGameChangesInTurnInTheOrderItChangesThem() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);

    List<Reported> reported = write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(
        List.of(
            new Reported(position(1, 6, 5), content(DOOR_LOWER)),
            new Reported(position(1, 7, 5), content(DOOR_UPPER)),
            new Reported(position(1, 5, 6), content(TORCH_SOUTH))),
        reported);
  }

  /// When the game sets the written cell again in the same call, as it turns lava written beside
  /// water to obsidian, the write reports its own cell, once, with the lava it held before the game
  /// set it again. The write setting the cell is not reported, as the test above pins for a write
  /// the game does not set again.
  @Test
  void aWriteReportsItsOwnCellWhenTheGameSetsItAgain() {
    var cells = new CellAccess();
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(1, 5, 5), STONE);
    states.put(new BlockPos(2, 5, 5), WATER);
    ReactingLevel level = level(cells, Set.of(new ChunkPos(0, 0)), states);
    level.placed.put(LAVA, OBSIDIAN);

    List<Reported> reported = write(cells, level, new BlockPos(1, 5, 5), LAVA, ItemDrops.SUPPRESS);

    assertEquals(List.of(new Reported(position(1, 5, 5), content(LAVA))), reported);
    assertEquals(OBSIDIAN, level.source.chunk.states.get(new BlockPos(1, 5, 5)));
  }

  /// When the game throws from inside a write after a shape update removed the door, the cells it
  /// was about to set before the throw have been reported, each before it changed, so the core has
  /// fenced their chunks. The throw goes on to the caller, and the write no longer suppresses
  /// drops.
  @Test
  void aWriteTheGameThrowsFromHasReportedTheCellsItChangedBeforeTheThrow() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    var sets = new AtomicInteger();
    // The fourth cell the game sets is the torch, after both halves of the door are gone.
    level.meanwhile =
        () -> {
          if (sets.incrementAndGet() == 4) {
            throw new IllegalStateException("a block threw from its neighbor update");
          }
        };
    var reported = new ArrayList<Reported>();

    assertThrows(
        IllegalStateException.class,
        () ->
            cells.write(
                new CellAccess.WriteInput(
                    level,
                    new BlockPos(1, 5, 5),
                    content(AIR),
                    ItemDrops.SUPPRESS,
                    (cell, held) -> reported.add(new Reported(cell, held)))));

    assertEquals(
        List.of(
            new Reported(position(1, 6, 5), content(DOOR_LOWER)),
            new Reported(position(1, 7, 5), content(DOOR_UPPER)),
            new Reported(position(1, 5, 6), content(TORCH_SOUTH))),
        reported);
    assertEquals(AIR, level.source.chunk.states.get(new BlockPos(1, 6, 5)));
    assertEquals(AIR, level.source.chunk.states.get(new BlockPos(1, 7, 5)));
    assertEquals(TORCH_SOUTH, level.source.chunk.states.get(new BlockPos(1, 5, 6)));
    assertFalse(cells.dropsSuppressed(level));
  }

  /// A cell the game sets more than once in one write is reported once, with what it held before
  /// the first time, not with what an earlier setting left in it. Here the game turns a lever on
  /// and then removes it.
  @Test
  void aCellTheGameSetsTwiceIsReportedWithWhatItHeldBeforeTheFirstTime() {
    var cells = new CellAccess();
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(1, 5, 5), STONE);
    states.put(new BlockPos(1, 6, 5), LEVER);
    ReactingLevel level = level(cells, Set.of(new ChunkPos(0, 0)), states);
    level.reactions.put(
        new BlockPos(1, 5, 5),
        List.of(
            new Reaction(new BlockPos(1, 6, 5), LEVER.setValue(LeverBlock.POWERED, true), false),
            new Reaction(new BlockPos(1, 6, 5), AIR, true)));

    List<Reported> reported = write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(List.of(new Reported(position(1, 6, 5), content(LEVER))), reported);
  }

  /// With drops suppressed, no block the game removes in turn drops its item, and once the write
  /// returns, the game drops items again.
  @Test
  void aWriteThatSuppressesDropsKeepsTheBlocksTheGameRemovesFromDropping() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);

    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(List.of(), level.dropped);
    assertFalse(cells.dropsSuppressed(level));
  }

  private static org.assemblyengine.sync.protocol.ChunkPos chunk(int cx, int cz) {
    return new org.assemblyengine.sync.protocol.ChunkPos(cx, cz);
  }

  /// An item the game would drop at a cell, made as the level's fake game makes it.
  private static PoppedItem itemAt(BlockPos at) {
    PoppedItem item = TicketsTest.allocate(PoppedItem.class);
    item.at = at;
    return item;
  }

  /// With drops held, no block the game removes drops into the level while the write runs. The
  /// entities are added, in the order the game dropped them, when the core releases them, and none
  /// is held after.
  @Test
  void aWriteThatHoldsDropsKeepsTheItemsOutOfTheLevelUntilTheyAreReleased() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);

    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);

    assertEquals(List.of(), level.dropped);
    assertEquals(List.of(chunk(0, 0), chunk(0, 0)), cells.heldChunks(level));
    assertFalse(cells.dropsSuppressed(level));

    cells.releaseHeld(level, 2);

    assertEquals(List.of(new BlockPos(1, 6, 5), new BlockPos(1, 5, 6)), level.dropped);
    assertEquals(List.of(), cells.heldChunks(level));
  }

  /// The core adds the held items in groups, so a release of the first of them adds those and goes
  /// on holding the others, which a later release adds after them.
  @Test
  void aReleaseOfTheFirstItemsAddsThemInOrderAndKeepsTheOthersHeld() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);

    cells.releaseHeld(level, 1);

    assertEquals(List.of(new BlockPos(1, 6, 5)), level.dropped);
    assertEquals(List.of(chunk(0, 0)), cells.heldChunks(level));

    cells.releaseHeld(level, 1);

    assertEquals(List.of(new BlockPos(1, 6, 5), new BlockPos(1, 5, 6)), level.dropped);
    assertEquals(List.of(), cells.heldChunks(level));
  }

  /// A refusal ends the handoff at that item. The game may already have added an earlier item, so
  /// the failed group cannot be retried.
  @ParameterizedTest
  @ValueSource(ints = {0, 1})
  void aRefusedItemFailsTheReleaseBeforeAddingLaterItems(int accepted) {
    var cells = new CellAccess();
    var support = new BlockPos(1, 5, 5);
    List<BlockPos> drops = List.of(support.above(), support.south(), support.east());
    ReactingLevel level =
        level(
            cells,
            Set.of(new ChunkPos(0, 0)),
            Map.of(support, STONE, drops.get(0), LEVER, drops.get(1), LEVER, drops.get(2), LEVER));
    level.reactions.put(support, drops.stream().map(at -> new Reaction(at, AIR, true)).toList());
    var attempts = new ArrayList<BlockPos>();
    level.acceptsEntity =
        entity -> {
          attempts.add(((PoppedItem) entity).at);
          return attempts.size() <= accepted;
        };

    write(cells, level, support, AIR, ItemDrops.HOLD);

    var refused = assertThrows(HeldDropRefused.class, () -> cells.releaseHeld(level, drops.size()));
    assertEquals(accepted, refused.added());
    assertEquals(drops.subList(0, accepted + 1), attempts);
    assertEquals(drops.subList(0, accepted), level.dropped);
    assertEquals(List.of(chunk(0, 0), chunk(0, 0), chunk(0, 0)), cells.heldChunks(level));
  }

  /// The game removes a replaced block's entity itself, so its container spills its contents as
  /// items, which are held. Removing it first, as a write that suppresses drops does, would delete
  /// the contents.
  @Test
  void aWriteThatHoldsDropsLeavesTheReplacedBlocksEntityToTheGame() {
    var cells = new CellAccess();
    ReactingLevel holding = doorAndTorchOnStone(cells);
    ReactingLevel suppressing = doorAndTorchOnStone(cells);

    write(cells, holding, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);
    write(cells, suppressing, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(List.of(), holding.removed);
    assertEquals(List.of(new BlockPos(1, 5, 5)), suppressing.removed);
  }

  /// Discarding what a write held means no entity is ever added, even by a release that follows.
  @Test
  void aDiscardedItemIsNeverAdded() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);

    cells.discardHeld(level);
    cells.releaseHeld(level, 0);

    assertEquals(List.of(), level.added);
    assertEquals(List.of(), cells.heldChunks(level));
  }

  /// A write the game throws from has held the items the game dropped before the throw, and the
  /// core discards them when it fails the transaction.
  @Test
  void aWriteTheGameThrowsFromHasHeldTheItemsDroppedBeforeTheThrow() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    var sets = new AtomicInteger();
    level.meanwhile =
        () -> {
          if (sets.incrementAndGet() == 4) {
            throw new IllegalStateException("a block threw from its neighbor update");
          }
        };

    assertThrows(
        IllegalStateException.class,
        () ->
            cells.write(
                new CellAccess.WriteInput(
                    level,
                    new BlockPos(1, 5, 5),
                    content(AIR),
                    ItemDrops.HOLD,
                    (cell, held) -> {})));

    assertEquals(List.of(), level.added);
    assertEquals(List.of(chunk(0, 0), chunk(0, 0)), cells.heldChunks(level));

    cells.discardHeld(level);

    assertEquals(List.of(), cells.heldChunks(level));
    assertEquals(List.of(), level.added);
  }

  /// The held items' chunks come one per item, in the order the game dropped them.
  @Test
  void theChunksOfTheHeldItemsComeOnePerItemInTheOrderTheGameDroppedThem() {
    var cells = new CellAccess();
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(1, 5, 5), STONE);
    ReactingLevel level = level(cells, Set.of(new ChunkPos(0, 0)), states);
    level.reactions.put(
        new BlockPos(1, 5, 5),
        List.of(
            new Reaction(new BlockPos(16, 6, 5), AIR, true),
            new Reaction(new BlockPos(17, 6, 5), AIR, true),
            new Reaction(new BlockPos(1, 6, -3), AIR, true),
            new Reaction(new BlockPos(1, 6, 5), AIR, true)));

    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);

    assertEquals(
        List.of(chunk(1, 0), chunk(1, 0), chunk(0, -1), chunk(0, 0)), cells.heldChunks(level));
  }

  /// An item added while no write runs, or by a write that suppresses drops, is not held by the
  /// hook: the first goes to the world, and the second is refused and forgotten.
  @Test
  void anItemOutsideAWriteIsNotHeldAndOneInASuppressingWriteIsNotKept() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);

    assertFalse(cells.keepsOut(level, itemAt(new BlockPos(1, 6, 5))));
    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(List.of(), cells.heldChunks(level));
  }

  /// A cell in a chunk the game does not hold is not reported: the executor holds the whole reach
  /// of a unit, so it is no collateral cell.
  @Test
  void aCellInAChunkTheGameDoesNotHoldIsNotReported() {
    var cells = new CellAccess();
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(15, 5, 5), STONE);
    states.put(new BlockPos(15, 6, 5), LEVER);
    BlockState torchEast = TORCH_SOUTH.setValue(WallTorchBlock.FACING, Direction.EAST);
    states.put(new BlockPos(16, 5, 5), torchEast);
    ReactingLevel level = level(cells, Set.of(new ChunkPos(0, 0)), states);
    level.reactions.put(
        new BlockPos(15, 5, 5),
        List.of(
            new Reaction(new BlockPos(16, 5, 5), AIR, true),
            new Reaction(new BlockPos(15, 6, 5), AIR, true)));

    List<Reported> reported = write(cells, level, new BlockPos(15, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(List.of(new Reported(position(15, 6, 5), content(LEVER))), reported);
  }

  /// A write covers only the calls of its own level on its own thread: a cell another level sets
  /// meanwhile, or one another thread reports, is not one the write changed, and neither has its
  /// drops suppressed.
  @Test
  void aWriteCoversOnlyItsOwnLevelOnItsOwnThread() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    ReactingLevel other = level(cells, Set.of(new ChunkPos(0, 0)), Map.of());
    BlockPos elsewhere = new BlockPos(3, 5, 5);
    level.source.chunk.states.put(elsewhere, STONE);
    var suppressedElsewhere = new ArrayList<Boolean>();
    var suppressedHere = new ArrayList<Boolean>();
    level.meanwhile =
        () -> {
          cells.settingBlock(other, elsewhere);
          suppressedElsewhere.add(cells.dropsSuppressed(other));
          onAnotherThread(() -> {
            cells.settingBlock(level, elsewhere);
            suppressedElsewhere.add(cells.dropsSuppressed(level));
          });
          suppressedHere.add(cells.dropsSuppressed(level));
        };

    List<Reported> reported = write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.SUPPRESS);

    assertEquals(
        List.of(position(1, 6, 5), position(1, 7, 5), position(1, 5, 6)),
        reported.stream().map(Reported::at).toList());
    assertFalse(suppressedElsewhere.isEmpty());
    assertFalse(suppressedElsewhere.contains(true), suppressedElsewhere.toString());
    assertFalse(suppressedHere.isEmpty());
    assertTrue(suppressedHere.stream().allMatch(suppressed -> suppressed));
  }

  /// A write that holds drops covers only its own level on its own thread: an item another level
  /// adds meanwhile, or one another thread adds, is the game's to add, and is not held, or it would
  /// later be added to the write's level.
  @Test
  void aWriteThatHoldsDropsKeepsOutOnlyTheItemsOfItsOwnLevelOnItsOwnThread() {
    var cells = new CellAccess();
    ReactingLevel level = doorAndTorchOnStone(cells);
    ReactingLevel other = level(cells, Set.of(new ChunkPos(0, 0)), Map.of());
    var keptOutElsewhere = new ArrayList<Boolean>();
    level.meanwhile =
        () -> {
          keptOutElsewhere.add(cells.keepsOut(other, itemAt(new BlockPos(40, 6, 5))));
          onAnotherThread(
              () -> keptOutElsewhere.add(cells.keepsOut(level, itemAt(new BlockPos(41, 6, 5)))));
        };

    write(cells, level, new BlockPos(1, 5, 5), AIR, ItemDrops.HOLD);

    assertFalse(keptOutElsewhere.isEmpty());
    assertFalse(keptOutElsewhere.contains(true), keptOutElsewhere.toString());
    assertEquals(List.of(chunk(0, 0), chunk(0, 0)), cells.heldChunks(level));
    assertEquals(List.of(), cells.heldChunks(other));
  }

  /// A torch hung at (16,5,5) on the stone at (15,5,5), across the edge between two chunks.
  private static ReactingLevel torchAcrossTheChunkEdge(Set<ChunkPos> held) {
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(15, 5, 5), STONE);
    states.put(new BlockPos(16, 5, 5), TORCH_SOUTH.setValue(WallTorchBlock.FACING, Direction.EAST));
    return level(new CellAccess(), held, states);
  }

  private static final Set<ChunkPos> BOTH_CHUNKS = Set.of(new ChunkPos(0, 0), new ChunkPos(1, 0));

  /// The game's own rule decides that a wall torch whose wall would become air would be removed,
  /// and that one whose wall would be another stone would stay; the game holds the wall throughout.
  @Test
  void aTorchLosesItsSupportOnlyToContentThatWouldNotHoldIt() {
    ReactingLevel level = torchAcrossTheChunkEdge(BOTH_CHUNKS);
    var torch = new BlockPos(16, 5, 5);
    var wall = new BlockPos(15, 5, 5);

    assertTrue(CellAccess.losesSupport(level, torch, wall, content(AIR)));
    assertFalse(
        CellAccess.losesSupport(level, torch, wall, content(Blocks.GRANITE.defaultBlockState())));
    assertEquals(STONE, level.source.chunk.states.get(wall));
  }

  /// A cell that is not the support of the block beside it takes nothing from it, whatever it would
  /// hold, and neither does a cell beside a block that has no support.
  @Test
  void aCellThatIsNotTheSupportTakesNothing() {
    ReactingLevel level = torchAcrossTheChunkEdge(BOTH_CHUNKS);
    level.source.chunk.states.put(new BlockPos(16, 5, 6), STONE);

    assertFalse(
        CellAccess.losesSupport(
            level, new BlockPos(16, 5, 5), new BlockPos(16, 5, 6), content(AIR)));
    assertFalse(
        CellAccess.losesSupport(
            level, new BlockPos(15, 5, 5), new BlockPos(16, 5, 5), content(AIR)));
  }

  /// A block that cannot survive beside the cell, though the cell is not its support, loses nothing
  /// to the cell: a cactus beside stone is not kept by the game, but it stands on the cactus below
  /// it, so only that cell is its support.
  @Test
  void aBlockThatDoesNotSurviveBesideTheCellButIsNotSupportedByItLosesNothing() {
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(15, 5, 5), STONE);
    states.put(new BlockPos(16, 4, 5), Blocks.CACTUS.defaultBlockState());
    states.put(new BlockPos(16, 5, 5), Blocks.CACTUS.defaultBlockState());
    ReactingLevel level = level(new CellAccess(), BOTH_CHUNKS, states);

    assertFalse(
        CellAccess.losesSupport(
            level, new BlockPos(16, 5, 5), new BlockPos(15, 5, 5), content(STONE)));
  }

  /// Both cells' chunks must be held: the question is never answered by loading a chunk.
  @Test
  void aSupportInAChunkTheGameDoesNotHoldIsABrokenInvariant() {
    ReactingLevel level = torchAcrossTheChunkEdge(Set.of(new ChunkPos(1, 0)));

    assertThrows(
        IllegalStateException.class,
        () ->
            CellAccess.losesSupport(
                level, new BlockPos(16, 5, 5), new BlockPos(15, 5, 5), content(AIR)));
  }

  /// A block above or below a cell is asked about like one beside it: a torch that stands on the
  /// cell is lost when the cell becomes air and kept when it becomes another solid block, and a
  /// lantern that hangs from the cell is lost when the cell becomes air.
  @Test
  void aBlockAboveOrBelowACellLosesItsSupportOnlyToContentThatWouldNotHoldIt() {
    var states = new LinkedHashMap<BlockPos, BlockState>();
    states.put(new BlockPos(5, 5, 5), STONE);
    states.put(new BlockPos(5, 6, 5), Blocks.TORCH.defaultBlockState());
    states.put(new BlockPos(9, 8, 5), STONE);
    states.put(
        new BlockPos(9, 7, 5),
        Blocks.LANTERN.defaultBlockState().setValue(LanternBlock.HANGING, true));
    ReactingLevel level = level(new CellAccess(), Set.of(new ChunkPos(0, 0)), states);
    var floor = new BlockPos(5, 5, 5);
    var torch = new BlockPos(5, 6, 5);
    var ceiling = new BlockPos(9, 8, 5);
    var lantern = new BlockPos(9, 7, 5);

    assertTrue(CellAccess.losesSupport(level, torch, floor, content(AIR)));
    assertFalse(
        CellAccess.losesSupport(level, torch, floor, content(Blocks.GRANITE.defaultBlockState())));
    assertTrue(CellAccess.losesSupport(level, lantern, ceiling, content(AIR)));
    assertFalse(
        CellAccess.losesSupport(
            level, lantern, ceiling, content(Blocks.GRANITE.defaultBlockState())));
    // A torch asks nothing of the cell above it, nor a hanging lantern of the one below it.
    assertFalse(CellAccess.losesSupport(level, torch, new BlockPos(5, 7, 5), content(AIR)));
    assertFalse(CellAccess.losesSupport(level, lantern, new BlockPos(9, 6, 5), content(AIR)));
    assertEquals(STONE, level.source.chunk.states.get(floor));
  }

  /// The reader the game's rule is asked of shows one cell changed, with no block entity there, and
  /// refuses to read a chunk the game does not hold rather than load it.
  @Test
  void theChangedLevelReadsOnlyHeldChunks() {
    ReactingLevel level = torchAcrossTheChunkEdge(Set.of(new ChunkPos(0, 0)));
    var changed = new OneCellChanged(level, new BlockPos(15, 5, 5), AIR);

    assertEquals(AIR, changed.getBlockState(new BlockPos(15, 5, 5)));
    assertNull(changed.getBlockEntity(new BlockPos(15, 5, 5)));
    assertEquals(
        STONE,
        new OneCellChanged(level, new BlockPos(1, 1, 1), AIR)
            .getBlockState(new BlockPos(15, 5, 5)));
    assertThrows(IllegalStateException.class, () -> changed.getBlockState(new BlockPos(16, 5, 5)));
    assertThrows(IllegalStateException.class, () -> changed.getChunk(1, 0, ChunkStatus.FULL, true));
    assertNull(changed.getChunk(1, 0, ChunkStatus.FULL, false));
  }
}
