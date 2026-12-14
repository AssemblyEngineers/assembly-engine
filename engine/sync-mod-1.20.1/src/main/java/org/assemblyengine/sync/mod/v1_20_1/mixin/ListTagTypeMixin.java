package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.io.DataInput;
import java.io.IOException;
import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Labels the list parser's invalid length, element type and nesting rejections at their origin.
@Mixin(targets = "net.minecraft.nbt.ListTag$1")
abstract class ListTagTypeMixin {
  /// The count follows the list's element type and precedes its element data.
  @Redirect(
      method = "load",
      at = @At(value = "INVOKE", target = "Ljava/io/DataInput;readInt()I", ordinal = 0))
  int assemblySyncNbtLength(DataInput input) throws IOException {
    return SavedRecordDecoding.length(input);
  }

  /// Marks only exceptions constructed by the parser's own content checks.
  @Redirect(method = "load", at = @At(value = "NEW", target = "java/lang/RuntimeException"))
  RuntimeException assemblySyncRejectedNbt(String message) {
    return SavedRecordDecoding.rejectedNbt(message);
  }
}
