package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.assemblyengine.engine.core.EngineIoException;

/// The exclusive lock on the site's components that a run of `ae component add` holds from its
/// first step until `ae.lock` is in place, so that two runs never add to one lock at once. Its file
/// stays after the run, since removing it would let two runs lock two files of one name.
final class ComponentsLock implements AutoCloseable {
  private static final String DIRECTORY = ".ae";
  private static final String FILE = DIRECTORY + "/components.lock";

  private final FileChannel channel;
  private final FileLock lock;

  private ComponentsLock(FileChannel channel, FileLock lock) {
    this.channel = channel;
    this.lock = lock;
  }

  /// Takes the lock, waiting while another process holds it. A second take in one process while the
  /// first is held is a fault of the caller.
  static ComponentsLock take(Path site) throws EngineIoException {
    try {
      Files.createDirectories(site.resolve(DIRECTORY));
      FileChannel channel =
          FileChannel.open(site.resolve(FILE), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
      try {
        return new ComponentsLock(channel, channel.lock());
      } catch (IOException | OverlappingFileLockException e) {
        channel.close();
        throw e;
      }
    } catch (IOException e) {
      throw new EngineIoException(FILE, "taking the lock of the components", e);
    }
  }

  /// Releases the lock.
  @Override
  public void close() throws EngineIoException {
    try (channel) {
      lock.release();
    } catch (IOException e) {
      throw new EngineIoException(FILE, "releasing the lock of the components", e);
    }
  }
}
