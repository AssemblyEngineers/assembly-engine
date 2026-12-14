package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.io.DataInput;
import java.io.IOException;
import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Identifies a negative long-array length as damaged NBT before allocation.
@Mixin(targets = "net.minecraft.nbt.LongArrayTag$1")
abstract class LongArrayTagTypeMixin {
  /// The first integer is the array length; its elements use long reads.
  @Redirect(
      method = "load",
      at = @At(value = "INVOKE", target = "Ljava/io/DataInput;readInt()I", ordinal = 0))
  int assemblySyncNbtLength(DataInput input) throws IOException {
    return SavedRecordDecoding.length(input);
  }
}
