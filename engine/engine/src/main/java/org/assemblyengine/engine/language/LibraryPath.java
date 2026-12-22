package org.assemblyengine.engine.language;

import java.util.Optional;
import java.util.regex.Pattern;

/// The string of a data member that names a file of a locked library: the library's id, a colon and
/// a path under the library's `data/`. It means the same in every design file, so what holds the
/// member plays no part in it.
///
/// @param library the library's id, as the lock's `libraries` keys it
/// @param path the path under the library's `data/`
public record LibraryPath(String library, String path) {
  // A library id has the form of a component id: lowercase `Name`s joined by `.`.
  private static final Pattern ID = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");

  /// Whether a string is meant to name a library's file, whether or not it has the form. A path of
  /// the owner's own file holds no colon, so one is enough to tell the two apart.
  public static boolean meant(String written) {
    return written.indexOf(':') >= 0;
  }

  /// The library and path a string names, or empty when it has not one colon, or the id or the path
  /// does not have its form.
  public static Optional<LibraryPath> read(String written) {
    String[] parts = written.split(":", -1);
    if (parts.length != 2 || !ID.matcher(parts[0]).matches() || !MemberChecks.dataPath(parts[1])) {
      return Optional.empty();
    }

    return Optional.of(new LibraryPath(parts[0], parts[1]));
  }

  /// Whether the path is of a solved file or a store, which a library keeps from other files.
  public boolean reserved() {
    return path.startsWith("solved/") || path.startsWith("stores/");
  }

  /// The path relative to the site of the file in the library's directory, or empty for a solved
  /// file or a store, which a library keeps from other files whatever is there.
  public Optional<String> file(String directory) {
    if (reserved()) {
      return Optional.empty();
    }

    return Optional.of(directory + "/" + Language.DATA_DIRECTORY + "/" + path);
  }
}
