package org.assemblyengine.sync.mod.v1_20_1.mixin;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/// Gives the chunk-save fence the level a chunk map saves for, which names the dimension of the
/// chunk being saved, and gives the snapshot read the chunks the game has let go of but not yet
/// queued for saving.
@Mixin(ChunkMap.class)
public interface ChunkMapAccessor {
  /// The level the chunk map belongs to.
  @Accessor("level")
  ServerLevel assemblySyncLevel();

  /// The holders the game keeps by chunk position, among them those whose chunk no ticket holds at
  /// full status any more and whose unload has not started.
  @Accessor("updatingChunkMap")
  Long2ObjectLinkedOpenHashMap<ChunkHolder> assemblySyncUpdating();

  /// The holders whose unload has started and whose save waits in the unload queue for a tick with
  /// time to spare.
  @Accessor("pendingUnloads")
  Long2ObjectLinkedOpenHashMap<ChunkHolder> assemblySyncPendingUnloads();
}
