package org.assemblyengine.authoring.api;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.extension.api.Name;

/// A file identity within one component's solver store.
///
/// @param owner the element that owns the file, or empty for a component-wide file
/// @param filename one filename of at most 128 ASCII characters. The base starts with a lowercase
///   letter and may continue with lowercase letters, digits and underscores. An optional extension
///   consists of a dot followed by one or more of those same characters.
public record StoreName(Optional<Name> owner, String filename) {
  private static final int MAX_NAME_BYTES = 128;
  private static final Pattern FILENAME = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z0-9_]+)?");

  /// Checks the filename independently of its optional owning element.
  ///
  /// @throws NullPointerException when the owner option or filename is null
  /// @throws IllegalArgumentException when the filename is invalid
  public StoreName {
    Objects.requireNonNull(owner, "a store name needs its ownership");
    Objects.requireNonNull(filename, "a store name needs its filename");
    if (filename.length() > MAX_NAME_BYTES || !FILENAME.matcher(filename).matches()) {
      throw new IllegalArgumentException("invalid solver store");
    }
  }

  /// Parses the exact component-relative spelling without normalizing any path segment.
  ///
  /// @param path a filename alone, or an element name and filename separated by a single slash
  /// @return the file identity with the owner set only when a prefix was supplied
  /// @throws NullPointerException when the path is null
  /// @throws IllegalArgumentException when the owner name or filename is invalid
  public static StoreName parse(String path) {
    int slash = path.indexOf('/');
    return slash < 0
        ? new StoreName(Optional.empty(), path)
        : new StoreName(Optional.of(new Name(path.substring(0, slash))), path.substring(slash + 1));
  }

  /// {@return the component-relative path, with an owner and slash prefix for an owned file or the
  /// bare filename for a component-wide file}
  public String path() {
    return owner.isEmpty() ? filename : owner.orElseThrow().text() + "/" + filename;
  }
}
