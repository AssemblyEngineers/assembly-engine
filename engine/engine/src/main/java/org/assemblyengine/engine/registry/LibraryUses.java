package org.assemblyengine.engine.registry;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.store.RegistryFiles;

/// The component ids a locked library uses. Reading them checks the library as a load does, and so
/// reaches the code that loads components. [LockedLibraries], which `ae check` reads, stays apart
/// from it for that reason.
public final class LibraryUses {
  private LibraryUses() {}

  /// The ids, read without loading a component, or nothing when the library is missing, edited or
  /// broken. The lock need not name all of them.
  ///
  /// @throws EngineIoException when reading the library fails
  public static Optional<List<String>> of(WorldView layout, Fingerprint library)
      throws EngineIoException {
    return Library.uses(RegistryFiles.of(layout), library);
  }

  /// The path of the file in which a locked library names what it uses, relative to the world.
  public static String file(WorldView layout, Fingerprint library) {
    return RegistryFiles.of(layout).library(library) + "/library.json";
  }
}
