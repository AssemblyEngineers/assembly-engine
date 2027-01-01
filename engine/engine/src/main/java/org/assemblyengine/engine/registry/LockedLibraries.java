package org.assemblyengine.engine.registry;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.RegistryFiles;

/// Where the libraries a site's `ae.lock` locks are. It reads the lock and nothing else of the
/// registry, so `ae check` can find the design files of the libraries without reaching the code
/// that loads components.
public final class LockedLibraries {
  private static final String DIRECTORY = ".ae/libraries/";

  private LockedLibraries() {}

  /// The path of the directory of each library a site's `ae.lock` locks, relative to the site, each
  /// once and in code point order, or nothing when the lock is refused.
  ///
  /// @throws EngineIoException when reading the lock fails
  public static Optional<List<String>> paths(Path site) throws EngineIoException {
    return paths(RegistryFiles.original(site));
  }

  /// Library paths named by the world lock, without loading any component.
  public static Optional<List<String>> paths(WorldView layout) throws EngineIoException {
    return paths(RegistryFiles.of(layout));
  }

  /// Keep the same code point ordering for either input layout.
  private static Optional<List<String>> paths(RegistryFiles files) throws EngineIoException {
    return switch (Lock.inspect(files).result()) {
      case Reading.Refused<Lock> _ -> Optional.empty();
      case Reading.Accepted<Lock> read ->
          Optional.of(
              read.value().libraries().values().stream()
                  .map(files::library)
                  .distinct()
                  .sorted(CodePointOrder.INSTANCE)
                  .toList());
    };
  }

  /// The path of a library's directory, relative to the site directory: `.ae/libraries/` and the
  /// digest of its locked fingerprint.
  public static String path(Fingerprint fingerprint) {
    return DIRECTORY + fingerprint.digits();
  }
}
