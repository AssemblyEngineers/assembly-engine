package org.assemblyengine.engine.registry;

import java.nio.file.Path;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.RegistryFiles;

/// Identifies watched paths of locked component jars without reading their contents, and reads the
/// lock and the jars it names without checking or loading any of them.
public final class LockedJars {
  private LockedJars() {}

  /// The bytes of a site's lock and of each jar it names, each jar by the path an editor compile
  /// records it under.
  ///
  /// @param lock the lock's bytes, or empty when the site has no lock file
  /// @param jars the bytes of each jar that is there, in code point order of its path
  /// @param absent the paths of the jars that are not there, in code point order
  public record Read(Optional<byte[]> lock, Map<String, byte[]> jars, Set<String> absent) {
    /// Copies the bytes and sorts the paths.
    public Read {
      lock = lock.map(byte[]::clone);
      var sorted = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      jars.forEach((path, bytes) -> sorted.put(path, bytes.clone()));
      jars = Collections.unmodifiableMap(sorted);
      var paths = new TreeSet<String>(CodePointOrder.INSTANCE);
      paths.addAll(absent);
      absent = Collections.unmodifiableSet(paths);
    }

    @Override
    public Optional<byte[]> lock() {
      return lock.map(byte[]::clone);
    }
  }

  /// Reads the lock and the jar of each component it names as an editor compile records them, a jar
  /// linked out of the site under its target's `file:` URI. A lock that is refused names no jar.
  ///
  /// @throws EngineIoException when reading the lock or a jar fails
  public static Read read(Path site) throws EngineIoException {
    return read(RegistryFiles.original(site));
  }

  /// Capture the world lock and the archives it names without loading a component.
  public static Read read(WorldView layout) throws EngineIoException {
    return read(RegistryFiles.of(layout));
  }

  /// Retain missing archives by their declared input paths.
  private static Read read(RegistryFiles files) throws EngineIoException {
    Lock.Inspection inspection = Lock.inspect(files);
    var jars = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    var absent = new TreeSet<String>(CodePointOrder.INSTANCE);
    if (inspection.result() instanceof Reading.Accepted<Lock> read) {
      for (Fingerprint fingerprint : read.value().components().values()) {
        ArchiveSource source = ArchiveSource.read(files.root(), files.jar(fingerprint));
        source
            .bytes()
            .ifPresentOrElse(
                bytes -> jars.put(source.inputPath(), bytes), () -> absent.add(source.inputPath()));
      }
    }
    return new Read(inspection.bytes(), jars, absent);
  }

  /// The captured identity of a locked jar matching an absolute watched path, if any.
  public static Optional<String> watched(Path site, Path watched) throws EngineIoException {
    return watched(RegistryFiles.original(site), watched);
  }

  /// Recognize the locked archive at its visible world path.
  public static Optional<String> watched(WorldView layout, Path watched) throws EngineIoException {
    return watched(RegistryFiles.of(layout), watched);
  }

  /// A refused lock names no watched archive.
  private static Optional<String> watched(RegistryFiles files, Path watched)
      throws EngineIoException {
    if (!watched.isAbsolute()) {
      return Optional.empty();
    }
    return switch (Lock.inspect(files).result()) {
      case Reading.Refused<Lock> _ -> Optional.empty();
      case Reading.Accepted<Lock> read -> watched(files, watched, read.value());
    };
  }

  /// Matches either a jar's locked path or its resolved target.
  private static Optional<String> watched(RegistryFiles files, Path watched, Lock lock)
      throws EngineIoException {
    for (Fingerprint fingerprint : lock.components().values()) {
      String path = files.jar(fingerprint);
      Path file = files.root().resolve(path).toAbsolutePath().normalize();
      String identity = ArchiveSource.inputPath(files.root(), file, path);
      if (watched.normalize().equals(file)) {
        return Optional.of(identity);
      }
      Optional<Path> target = ArchiveSource.resolvedPath(file, path);
      if (target.isPresent() && target.equals(ArchiveSource.resolvedPath(watched, ""))) {
        return Optional.of(identity);
      }
    }
    return Optional.empty();
  }
}
