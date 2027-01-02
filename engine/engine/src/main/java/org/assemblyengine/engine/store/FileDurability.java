package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/// The persistence boundary for store transactions. Forcing a file persists its bytes. Forcing a
/// directory persists its immediate entries, so the transaction must also force any ancestors that
/// make a new entry reachable.
@FunctionalInterface
public interface FileDurability {
  FileDurability SYSTEM = (_, channel) -> channel.force(true);

  /// Forces an open channel, with its path identifying the file or directory being forced.
  void force(Path path, FileChannel channel) throws IOException;

  /// Forces a directory or a file that was already written.
  default void force(Path path) throws IOException {
    // Survey only: Windows refuses to open a directory as a channel.
    if (java.io.File.separatorChar == '\\' && java.nio.file.Files.isDirectory(path)) return;
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
      force(path, channel);
    }
  }

  /// Persist a new, moved or removed directory entry.
  default void syncParent(Path path) throws IOException {
    force(java.util.Objects.requireNonNull(path.getParent()));
  }

  /// Forces the bytes through the channel that wrote them, including on a write-only file.
  default void write(Path path, byte[] bytes, StandardOpenOption... options) throws IOException {
    try (FileChannel channel = FileChannel.open(path, options)) {
      ByteBuffer buffer = ByteBuffer.wrap(bytes);
      while (buffer.hasRemaining()) {
        channel.write(buffer);
      }
      force(path, channel);
    }
  }
}
