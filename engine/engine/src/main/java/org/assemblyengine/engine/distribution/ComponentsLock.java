package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.store.RegistryFiles;

/// The exclusive lock on the site's components that a run of an `ae component` command holds from
/// its first step until `ae.lock` is in place, so that two runs never change one lock at once. Its
/// file stays after the run, since removing it would let two runs lock two files of one name.
final class ComponentsLock implements AutoCloseable {
  private final String path;

  private final FileChannel channel;
  private final FileLock lock;

  private ComponentsLock(String path, FileChannel channel, FileLock lock) {
    this.path = path;
    this.channel = channel;
    this.lock = lock;
  }

  /// Takes the lock, waiting while another process holds it. A second take in one process while the
  /// first is held is a fault of the caller.
  static ComponentsLock take(RegistryFiles files) throws EngineIoException {
    String path = files.store() + "/components.lock";
    try {
      Files.createDirectories(files.root().resolve(files.store()));
      FileChannel channel =
          FileChannel.open(
              files.root().resolve(path),
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE,
              java.nio.file.LinkOption.NOFOLLOW_LINKS);
      try {
        return new ComponentsLock(path, channel, channel.lock());
      } catch (IOException | OverlappingFileLockException e) {
        channel.close();
        throw e;
      }
    } catch (IOException e) {
      throw new EngineIoException(path, "taking the lock of the components", e);
    }
  }

  /// Releases the lock.
  @Override
  public void close() throws EngineIoException {
    try (channel) {
      lock.release();
    } catch (IOException e) {
      throw new EngineIoException(path, "releasing the lock of the components", e);
    }
  }
}
