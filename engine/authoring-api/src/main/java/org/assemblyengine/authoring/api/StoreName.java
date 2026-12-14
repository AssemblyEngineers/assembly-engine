package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.extension.api.Name;

/// A component-wide filename or a filename owned by one element in the component store.
public record StoreName(Optional<Name> owner, String filename) {
  private static final int MAX_NAME_BYTES = 128;
  private static final Pattern FILENAME = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?");

  /// Validates the filename independently of its optional owning element.
  public StoreName {
    Objects.requireNonNull(owner, "a store name needs its ownership");
    Objects.requireNonNull(filename, "a store name needs its filename");
    if (filename.length() > MAX_NAME_BYTES || !FILENAME.matcher(filename).matches()) {
      throw new IllegalArgumentException("invalid solver store");
    }
  }

  /// Parses the exact component-relative spelling without normalizing any path segment.
  public static StoreName parse(String path) {
    int slash = path.indexOf('/');
    return slash < 0
        ? new StoreName(Optional.empty(), path)
        : new StoreName(Optional.of(new Name(path.substring(0, slash))), path.substring(slash + 1));
  }

  /// The component-relative path used for ordering, review and fingerprinting.
  public String path() {
    return owner.isEmpty() ? filename : owner.orElseThrow().text() + "/" + filename;
  }
}
