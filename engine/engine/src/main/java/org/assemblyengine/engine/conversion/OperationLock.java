package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.LockedInput;
import org.assemblyengine.engine.store.FileDurability;

/// Use the lock shared with original writers. Never replace an existing lock inode.
final class OperationLock implements AutoCloseable {
  private final Path root;
  private final FileDurability disk;
  private List<String> temporary;
  private final LockedInput held;

  /// Retain the open channel for the entire operation, including publication and cleanup.
  private OperationLock(Path root, List<String> temporary, LockedInput held, FileDurability disk) {
    this.disk = disk;
    this.root = root;
    this.temporary = temporary;
    this.held = held;
  }

  /// Only the directories and lock created by this attempt may be omitted from its recheck.
  static OperationLock acquire(Path root) throws IOException {
    return acquire(root, FileDurability.SYSTEM);
  }

  /// Persist any temporary lock paths with the same boundary as the transaction.
  static OperationLock acquire(Path root, FileDurability disk) throws IOException {
    synchronized (LockedInput.MONITOR) {
      return createAndOpen(root, disk);
    }
  }

  /// Serialize creation with inspection and retirement of the temporary lock paths.
  private static OperationLock createAndOpen(Path root, FileDurability disk) throws IOException {
    root = root.toRealPath();
    Path file = root.resolve(Journal.LOCK);
    if (LockedInput.active(file)) throw new IOException("The original index is busy.");
    var temporary = new ArrayList<String>();
    for (String path : List.of(".ae", ".ae/index")) {
      Path directory = root.resolve(path);
      if (Files.notExists(directory, LinkOption.NOFOLLOW_LINKS)) {
        Files.createDirectory(directory);
        temporary.add(path);
        disk.syncParent(directory);
      }
      if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
        throw new IOException("Unsafe legacy lock directory: " + path);
      }
    }
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
      Files.createFile(file);
      temporary.add(Journal.LOCK);
      disk.syncParent(file);
    }
    return open(root, List.copyOf(temporary), disk);
  }

  /// Completion recovery must never recreate an inode already retired by an earlier attempt.
  static OperationLock existing(Path root) throws IOException {
    synchronized (LockedInput.MONITOR) {
      for (String path : List.of(".ae", ".ae/index")) {
        if (!Files.isDirectory(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
          throw new IOException("Unsafe legacy lock directory: " + path);
        }
      }
      return open(root, List.of(), FileDurability.SYSTEM);
    }
  }

  /// Bind the path to the same inode on both sides of the exclusive acquisition.
  private static OperationLock open(Path root, List<String> temporary, FileDurability disk)
      throws IOException {
    Path file = root.resolve(Journal.LOCK);
    if (LockedInput.active(file)) throw new IOException("The original index is busy.");
    ArchiveEntry.checkFile(
        file,
        Files.readAttributes(
            file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS));
    String identity = LockedInput.identity(file);
    FileChannel channel =
        FileChannel.open(
            file, StandardOpenOption.READ, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
    try {
      var lock = channel.tryLock();
      if (lock == null) throw new IOException("The original index is busy.");
      if (!identity.equals(LockedInput.identity(file)))
        throw new IOException("Changed index lock.");
      var held = new LockedInput(file, channel, lock, identity);
      LockedInput.register(file, held);
      return new OperationLock(root, temporary, held, disk);
    } catch (OverlappingFileLockException failure) {
      channel.close();
      throw new IOException("The original index is busy.", failure);
    } catch (IOException failure) {
      channel.close();
      throw failure;
    }
  }

  /// The pathname must still designate the open, locked inode, even for equal-sized replacements.
  static String requireIdentity(Path root) throws IOException {
    return LockedInput.requireIdentity(root.resolve(Journal.LOCK));
  }

  FileLock lock() {
    return held.lock;
  }

  List<String> temporary() {
    return temporary;
  }

  /// Use only the checked pre-operation paths after reacquiring the same original inode.
  void resume(List<String> paths) {
    if (temporary.isEmpty()) temporary = List.copyOf(paths);
  }

  /// The temporary lock must still be empty and every parent must still be an ordinary directory.
  static void retire(Path root, List<String> paths, FileDurability disk) throws IOException {
    for (String path : paths.reversed()) {
      Path file = root.resolve(path);
      if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) continue;
      var entry = ArchiveEntry.inspect(root, path);
      if (path.equals(Journal.LOCK)) {
        if (entry.fingerprint().isEmpty() || entry.size() != 0)
          throw new IOException("Changed temporary lock.");
      } else {
        if (entry.fingerprint().isPresent())
          throw new IOException("Changed temporary directory: " + path);
        try (var children = Files.list(file)) {
          if (children.findAny().isPresent()) continue;
        }
      }
      Files.delete(file);
      disk.syncParent(file);
    }
  }

  /// If a journal remains, recovery must acquire this very same lock before acting.
  @Override
  public void close() throws IOException {
    synchronized (LockedInput.MONITOR) {
      FileChannel channel = held.channel;
      FileLock lock = held.lock;
      try (channel;
          lock) {
        Path sibling = root.resolveSibling("." + root.getFileName() + Journal.MARKER);
        if (!Files.notExists(sibling, LinkOption.NOFOLLOW_LINKS)
            || !Files.notExists(Completion.path(root), LinkOption.NOFOLLOW_LINKS)) return;
        retire(root, temporary, disk);
      } finally {
        LockedInput.forget(root.resolve(Journal.LOCK), held);
      }
    }
  }
}
