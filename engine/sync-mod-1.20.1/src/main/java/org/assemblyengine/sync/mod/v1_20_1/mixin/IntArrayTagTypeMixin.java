package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.io.DataInput;
import java.io.IOException;
import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Identifies a negative integer-array length while leaving negative elements intact.
@Mixin(targets = "net.minecraft.nbt.IntArrayTag$1")
abstract class IntArrayTagTypeMixin {
  /// Only the first integer is a length; later reads are element values.
  @Redirect(
      method = "load",
      at = @At(value = "INVOKE", target = "Ljava/io/DataInput;readInt()I", ordinal = 0))
  int assemblySyncNbtLength(DataInput input) throws IOException {
    return SavedRecordDecoding.length(input);
  }
}
