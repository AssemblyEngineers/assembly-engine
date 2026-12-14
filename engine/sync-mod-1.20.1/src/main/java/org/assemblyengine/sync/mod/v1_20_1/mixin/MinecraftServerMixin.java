package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.assemblyengine.sync.mod.v1_20_1.SyncHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/// Tells the sync mod when a tick starts, so a transaction does its work one tick at a time.
@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {
  /// Releases the tasks that were waiting for the next tick.
  @Inject(method = "tickServer", at = @At("HEAD"))
  void assemblySyncTicking(BooleanSupplier hasTimeLeft, CallbackInfo callback) {
    SyncHooks.ticking();
  }
}
