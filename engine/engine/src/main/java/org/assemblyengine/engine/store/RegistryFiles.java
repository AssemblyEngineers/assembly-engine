package org.assemblyengine.engine.store;

import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.layout.WorldView;

/// The one lock and store selected before reading any registered component or library.
public record RegistryFiles(Path root, String lock, String store, List<String> features) {
  /// Captured component inputs without a world declaration have no feature authority.
  public RegistryFiles(Path root, String lock, String store) {
    this(root, lock, store, List.of());
  }

  /// The registration checks use only the current world's declared features.
  public RegistryFiles {
    features = List.copyOf(features);
  }

  /// Explicit original input for existing readers of historical material.
  public static RegistryFiles original(Path root) {
    return new RegistryFiles(root, "ae.lock", ".ae");
  }

  /// World-relative paths, even when the assembly lives in a subdirectory.
  public static RegistryFiles of(WorldView layout) {
    return new RegistryFiles(layout.root(), "world.lock", ".ae-world", layout.features());
  }

  /// The content-addressed engine archive.
  public String jar(Fingerprint fingerprint) {
    return store + "/components/" + fingerprint.digits() + ".jar";
  }

  /// The locked library root, including the digest of its complete inventory.
  public String library(Fingerprint fingerprint) {
    return store + "/libraries/" + fingerprint.digits();
  }
}
