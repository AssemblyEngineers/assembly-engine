package org.assemblyengine.sync.mod.v1_20_1.mixin;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import org.assemblyengine.sync.mod.v1_20_1.SyncHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/// Tells the sync mod when the dedicated server has loaded its world and when it begins to stop.
@Mixin(DedicatedServer.class)
abstract class DedicatedServerMixin {
  /// Starts the sync server once the world has loaded and the server is about to tick.
  @Inject(method = "initServer", at = @At("RETURN"))
  void assemblySyncStarted(CallbackInfoReturnable<Boolean> result) {
    if (result.getReturnValue()) {
      SyncHooks.started((MinecraftServer) (Object) this);
    }
  }

  /// Stops the sync server before the world saves and the server shuts down.
  @Inject(method = "stopServer", at = @At("HEAD"))
  void assemblySyncStopping(CallbackInfo callback) {
    SyncHooks.stopping();
  }
}
