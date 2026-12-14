package org.assemblyengine.sync.mod.v1_20_1.mixin;

import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import org.assemblyengine.sync.mod.v1_20_1.SyncHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/// The chunk-save fence: a chunk that holds a write whose journal flush is not confirmed does not
/// reach disk.
///
/// Every save of a chunk, the autosave, a `save-all` and the saves of a stop and of an unload, goes
/// through the chunk map's `save`. Refusing there leaves the chunk marked unsaved, and the
/// transaction keeps it loaded with a ticket, so it is saved after the fence lifts.
@Mixin(ChunkMap.class)
abstract class ChunkMapMixin {
  /// Skips the save of a chunk the fence holds.
  @Inject(
      method = "save(Lnet/minecraft/world/level/chunk/ChunkAccess;)Z",
      at = @At("HEAD"),
      cancellable = true)
  void assemblySyncFence(ChunkAccess chunk, CallbackInfoReturnable<Boolean> result) {
    ServerLevel level = ((ChunkMapAccessor) this).assemblySyncLevel();
    ChunkPos pos = chunk.getPos();
    if (SyncHooks.holdsSave(level.dimension().location().toString(), pos.x, pos.z)) {
      result.setReturnValue(false);
    }
  }
}
