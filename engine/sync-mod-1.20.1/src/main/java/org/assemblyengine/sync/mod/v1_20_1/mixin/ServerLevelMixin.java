package org.assemblyengine.sync.mod.v1_20_1.mixin;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import org.assemblyengine.sync.mod.v1_20_1.SyncHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/// Keeps the blocks a transaction's write removes from dropping items when drops are suppressed:
/// the written cell's block and every block the game removes in turn, and the blocks of a
/// restoration whatever the setting. When drops are held, it keeps the entities out of the level
/// too and hands them over to be added later or never.
///
/// A block drops its items as item entities the level adds, so refusing the entity here stops the
/// drop wherever in the game's call it comes from. The flag that suppresses drops cannot: the game
/// clears it from the flags it passes on to a neighbor's shape update, and a block that pops when
/// the one beside it changes never sees it.
@Mixin(ServerLevel.class)
abstract class ServerLevelMixin {
  /// Refuses an item entity while a write that suppresses or holds drops runs in this level.
  @Inject(
      method = "addFreshEntity(Lnet/minecraft/world/entity/Entity;)Z",
      at = @At("HEAD"),
      cancellable = true)
  void assemblySyncKeepDropsOut(Entity entity, CallbackInfoReturnable<Boolean> result) {
    if (entity instanceof ItemEntity item
        && SyncHooks.keepsOut((ServerLevel) (Object) this, item)) {
      result.setReturnValue(false);
    }
  }
}
