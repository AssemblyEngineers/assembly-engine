package org.assemblyengine.sync.mod.v1_20_1.mixin;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.assemblyengine.sync.mod.v1_20_1.SyncHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/// Reports each cell a level is about to set, so a transaction's write knows the cells the game
/// changed in turn, its collateral cells.
///
/// Every block the game sets goes through this `setBlock`: the three-argument form calls it, and so
/// do a shape update that changes or removes a neighbor and a block that pops when the one beside
/// it changes.
@Mixin(Level.class)
abstract class LevelMixin {
  /// Tells the sync mod before the cell changes, while it still holds what it held.
  @Inject(
      method =
          "setBlock(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;II)Z",
      at = @At("HEAD"))
  void assemblySyncSettingBlock(
      BlockPos at,
      BlockState state,
      int flags,
      int recursionLeft,
      CallbackInfoReturnable<Boolean> result) {
    SyncHooks.settingBlock((Level) (Object) this, at);
  }
}
