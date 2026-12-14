package org.assemblyengine.engine.render.asset;

import java.util.Optional;

/// The `version.json` of a client jar, read as an asset file is: it names the game version the jar
/// is of.
public final class VersionFile {
  private VersionFile() {}

  /// The `id` of the file, or nothing when the bytes are no accepted asset file (a JSON object with
  /// no member name twice in one object) or the object has no `id` that is a string.
  public static Optional<String> id(byte[] bytes) {
    return AssetJson.parse(bytes)
        .flatMap(object -> object.member("id"))
        .flatMap(
            id -> id instanceof AssetJson.Str text ? Optional.of(text.value()) : Optional.empty());
  }
}
