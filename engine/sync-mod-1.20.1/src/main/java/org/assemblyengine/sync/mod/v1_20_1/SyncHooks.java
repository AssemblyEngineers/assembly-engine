package org.assemblyengine.sync.mod.v1_20_1;

import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import org.assemblyengine.sync.core.SaveFence;

/// The moments of the server's life the mixins report, and what they ask. It is public because the
/// mixins live in another package, and it hands over to [SyncLifecycle], which stays
/// package-private.
public final class SyncHooks {
  private static final AtomicReference<Game1201> GAME = new AtomicReference<>();
  private static final AtomicReference<SaveFence> FENCE = new AtomicReference<>();

  private SyncHooks() {}

  /// The dedicated server has loaded its world and is about to tick.
  public static void started(MinecraftServer server) {
    SyncLifecycle.start(server);
  }

  /// The dedicated server begins to stop.
  public static void stopping() {
    SyncLifecycle.stop();
  }

  /// A server tick is starting: the tasks that waited for it may be handed to the server.
  public static void ticking() {
    Game1201 game = GAME.get();
    if (game != null) {
      game.tickStarting();
    }
  }

  /// Whether the chunk-save fence holds a chunk, which the game must then not save.
  public static boolean holdsSave(String dimension, int cx, int cz) {
    SaveFence fence = FENCE.get();
    return fence != null && fence.holds(dimension, cx, cz);
  }

  /// A level is about to set a cell, which the write that is running may have changed in turn.
  public static void settingBlock(Level level, BlockPos at) {
    Game1201 game = GAME.get();
    if (game != null) {
      game.settingBlock(level, at);
    }
  }

  /// Whether a level must not add an item entity now, because a write that suppresses or holds
  /// drops is running there. A write that holds drops keeps the entity to add it later.
  public static boolean keepsOut(Level level, ItemEntity item) {
    Game1201 game = GAME.get();
    return game != null && game.keepsOut(level, item);
  }

  /// Starts passing ticks, the cells a level sets and the item entities it adds to the game. It
  /// comes before the sync server starts ([SyncLifecycle#start(Game1201, SyncLifecycle.Starting)]).
  static void attach(Game1201 game) {
    GAME.set(game);
  }

  /// Starts passing saves to the fence. The fence stays after the sync server stops, so a chunk
  /// holding a write that is not durable is not saved by the stop either.
  static void fence(SaveFence fence) {
    FENCE.set(fence);
  }
}
