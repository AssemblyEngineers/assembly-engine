package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.io.DataInput;
import java.io.IOException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Identifies damaged NBT inside the worker's ordinary, ordered storage read.
@Mixin(RegionFileStorage.class)
abstract class RegionFileStorageMixin {
  /// Labels damaged NBT while leaving the worker's queue and storage ordering intact.
  @Redirect(
      method = "read",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/minecraft/nbt/NbtIo;read(Ljava/io/DataInput;)Lnet/minecraft/nbt/CompoundTag;"))
  CompoundTag assemblySyncDecode(DataInput input) throws IOException {
    return SavedRecordDecoding.read(input);
  }
}
