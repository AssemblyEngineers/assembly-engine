package org.assemblyengine.engine.receipt;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;

/// The file mechanics under the receipt store: writing a receipt file as a whole or not at all,
/// moving a receipt's directory into the store, and making directory entries durable. Everything a
/// receipt writes goes through here, so one place keeps the order that makes a stop safe: a file is
/// written to a scratch name in the site's `.ae` directory, forced to disk, and then moved into
/// place with one atomic move, and a directory entry is forced after the move.
final class ReceiptDirectory {
  private final Path scratch;

  /// The file mechanics of the site directory's receipt store.
  ReceiptDirectory(Path scratch) {
    this.scratch = scratch;
  }

  /// A new empty directory in the site's `.ae` directory, where a receipt's files are written
  /// before the directory is moved into the store, so that a stop leaves nothing in `receipts/`.
  Path scratchDirectory(String shown) throws EngineIoException {
    try {
      Files.createDirectories(scratch);
      return SiteDirectory.createScratchDirectory(scratch, "receipt");
    } catch (IOException e) {
      throw new EngineIoException(shown, "creating the receipt directory", e);
    }
  }

  /// Writes a file of a receipt as a whole or not at all: to a temporary file beside the receipts,
  /// made durable, then moved into place, so a stop never leaves half of `receipt.json` for a
  /// reader to find. The directory entry is made durable too.
  void place(Path directory, String name, byte[] bytes, String shown) throws EngineIoException {
    Path temporary = scratchFile(shown + "/" + name);
    try {
      try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }

        channel.force(true);
      }

      Files.move(temporary, directory.resolve(name), StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      discard(temporary, e);
      throw new EngineIoException(shown + "/" + name, "writing the receipt file", e);
    }
    // After the move the temporary name is free and another writer may already hold it, so a
    // failure here must not discard it.
    syncDirectory(directory, shown);
  }

  /// A new empty file in the site's `.ae` directory, on the same file system as the receipts so
  /// that moving it into place is atomic.
  private Path scratchFile(String shown) throws EngineIoException {
    try {
      Files.createDirectories(scratch);
      return SiteDirectory.createScratchFile(scratch, "receipt");
    } catch (IOException e) {
      throw new EngineIoException(shown, "writing the receipt file", e);
    }
  }

  /// Moves the directory holding both files of a receipt to its place in the store. Without
  /// `REPLACE_EXISTING` the move checks that the receipt's directory is absent and fails when it
  /// exists, then renames, and a directory that holds files moves only by a rename, which a reader
  /// sees whole or not at all. The rename replaces an empty directory in its way, so one created
  /// between the check and the rename is replaced; with `ATOMIC_MOVE` the check is skipped and
  /// every empty directory in its way would be.
  static void moveIntoStore(Path temporary, Path receipts, Path directory, String shown)
      throws EngineIoException {
    try {
      Files.createDirectories(receipts);
      Files.move(temporary, directory);
    } catch (IOException e) {
      throw new EngineIoException(shown, "creating the receipt directory", e);
    }
  }

  /// Removes a temporary file, or a temporary directory once it is empty, after a failed write, and
  /// keeps the failure that caused it.
  static void discard(Path temporary, IOException failure) {
    try {
      Files.deleteIfExists(temporary);
    } catch (IOException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  /// Makes a directory's entries durable.
  static void syncDirectory(Path directory, String shown) throws EngineIoException {
    // Survey only: Windows refuses to open a directory as a channel.
    if (java.io.File.separatorChar == '\\') return;
    try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
      channel.force(true);
    } catch (IOException e) {
      throw new EngineIoException(shown, "making the directory durable", e);
    }
  }
}
