package org.assemblyengine.sync.mod.v1_20_1.mixin;

import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Labels the compound parser's excessive-nesting rejection at its origin.
@Mixin(targets = "net.minecraft.nbt.CompoundTag$1")
abstract class CompoundTagTypeMixin {
  /// Marks only exceptions constructed by the parser's own content checks.
  @Redirect(method = "load", at = @At(value = "NEW", target = "java/lang/RuntimeException"))
  RuntimeException assemblySyncRejectedNbt(String message) {
    return SavedRecordDecoding.rejectedNbt(message);
  }
}
