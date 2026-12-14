package org.assemblyengine.engine.distribution;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.registry.SiteLock;

/// The files of the site that `ae component add` reads and writes besides the lock: the jars under
/// `.ae/components/` and `ae.lock` itself. A file is written under a temporary name beside its
/// place, made durable, and moved into place, so a stop never leaves half of one for a reader to
/// find.
final class SiteStore {
  private static final String LOCK = "ae.lock";
  private static final String SCRATCH = ".ae";
  private static final String COMPONENTS = ".ae/components";

  private SiteStore() {}

  /// The path of the jar of a fingerprint, relative to the site.
  static String jarPath(Fingerprint fingerprint) {
    return COMPONENTS + "/" + fingerprint.digits() + ".jar";
  }

  /// Whether the site holds the regular file at the path of the jar of this fingerprint and its
  /// bytes have the fingerprint.
  static boolean holds(Path site, Fingerprint fingerprint) throws EngineIoException {
    Path jar = site.resolve(jarPath(fingerprint));
    if (!Files.isRegularFile(jar)) {
      return false;
    }

    try {
      return Fingerprint.of(Files.readAllBytes(jar)).equals(fingerprint);
    } catch (IOException e) {
      throw new EngineIoException(jarPath(fingerprint), "reading the jar", e);
    }
  }

  /// Whether `ae.lock` now holds the bytes the run read at its start, or the site still has no lock
  /// when it had none.
  static boolean unchanged(Path site, SiteLock.Present read) throws EngineIoException {
    Path file = site.resolve(LOCK);
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      return read.bytes().isEmpty();
    }

    try {
      byte[] now = Files.readAllBytes(file);
      return read.bytes().filter(then -> Arrays.equals(then, now)).isPresent();
    } catch (IOException e) {
      throw new EngineIoException(LOCK, "reading the lock", e);
    }
  }

  /// Stores the bytes of a jar at the path of its fingerprint, leaving a file that already has them
  /// as it is and replacing any other. The caller makes the directory durable once every jar is in.
  static void storeJar(Path site, Fingerprint fingerprint, byte[] bytes) throws EngineIoException {
    String path = jarPath(fingerprint);
    if (holds(site, fingerprint)) {
      return;
    }

    try {
      Files.createDirectories(site.resolve(COMPONENTS));
    } catch (IOException e) {
      throw new EngineIoException(COMPONENTS, "creating the directory of the jars", e);
    }
    place(site.resolve(COMPONENTS), site.resolve(path), bytes, path);
  }

  /// Makes the entries of the directory of the jars durable, and the entry of that directory in
  /// `.ae` and of `.ae` in the site, since the run may have made either, and a lock that names jars
  /// in a directory a power loss took would be worse than no lock.
  static void syncJars(Path site) throws EngineIoException {
    syncDirectory(site.resolve(COMPONENTS), COMPONENTS);
    syncDirectory(site.resolve(SCRATCH), SCRATCH);
    syncDirectory(site, ".");
  }

  /// Writes `ae.lock` and makes it and the site directory durable.
  static void writeLock(Path site, byte[] bytes) throws EngineIoException {
    place(site.resolve(SCRATCH), site.resolve(LOCK), bytes, LOCK);
    syncDirectory(site, ".");
  }

  /// Writes the bytes under a temporary name in the scratch directory, makes them durable, and
  /// moves them to the target.
  private static void place(Path scratch, Path target, byte[] bytes, String shown)
      throws EngineIoException {
    Path temporary;
    try {
      temporary = SiteDirectory.createScratchFile(scratch, "add");
    } catch (IOException e) {
      throw new EngineIoException(shown, "writing the file", e);
    }

    try {
      try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes);
        while (buffer.hasRemaining()) {
          channel.write(buffer);
        }
        channel.force(true);
      }
      Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
    } catch (IOException e) {
      discard(temporary, e);
      throw new EngineIoException(shown, "writing the file", e);
    }
  }

  /// Removes a temporary file after a failed write, and keeps the failure that caused it.
  private static void discard(Path temporary, IOException failure) {
    try {
      Files.deleteIfExists(temporary);
    } catch (IOException cleanup) {
      failure.addSuppressed(cleanup);
    }
  }

  /// Makes the entries of a directory durable.
  private static void syncDirectory(Path directory, String shown) throws EngineIoException {
    try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
      channel.force(true);
    } catch (IOException e) {
      throw new EngineIoException(shown, "making the directory durable", e);
    }
  }
}
