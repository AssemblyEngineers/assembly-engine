package org.assemblyengine.sync.mod.v1_20_1.mixin;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.assemblyengine.sync.mod.v1_20_1.SavedRecordDecoding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/// Marks decode failures at the compression boundary while preserving raw external I/O errors.
@Mixin(RegionFile.class)
abstract class RegionFileMixin {
  /// Keeps compression failures distinct from errors reading the external file.
  @Redirect(
      method = "createChunkInputStream",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Lnet/minecraft/world/level/chunk/storage/RegionFileVersion;wrap(Ljava/io/InputStream;)Ljava/io/InputStream;"))
  InputStream assemblySyncDecompress(RegionFileVersion version, InputStream input)
      throws IOException {
    return SavedRecordDecoding.decompress(version, input);
  }

  /// Inspects the external record without treating failed attributes as absence.
  @Redirect(
      method = "createExternalChunkInputStream",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Ljava/nio/file/Files;isRegularFile(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z"))
  boolean assemblySyncExternalFile(Path path, LinkOption[] options) throws IOException {
    return SavedRecordDecoding.externalFile(path, options);
  }

  /// Marks errors below the decompressor at the filesystem input boundary.
  @Redirect(
      method = "createExternalChunkInputStream",
      at =
          @At(
              value = "INVOKE",
              target =
                  "Ljava/nio/file/Files;newInputStream(Ljava/nio/file/Path;[Ljava/nio/file/OpenOption;)Ljava/io/InputStream;"))
  InputStream assemblySyncExternalInput(Path path, OpenOption[] options) throws IOException {
    return SavedRecordDecoding.openExternal(path, options);
  }
}
