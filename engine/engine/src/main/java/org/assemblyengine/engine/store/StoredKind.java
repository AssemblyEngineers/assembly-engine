package org.assemblyengine.engine.store;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.assemblyengine.engine.layout.WorldView;

/// The two kinds of stored file, each with its own directory in the site.
public enum StoredKind {
  /// A stored snapshot, from a 200 answer to `GET /v1/snapshot`.
  SNAPSHOT("snapshots"),
  /// A stored registry dump, from a 200 answer to `GET /v1/registry`.
  REGISTRY("registry");

  private static final String EXTENSION = ".json";
  private static final Pattern FILE_NAME = Pattern.compile("[0-9a-f]{64}\\.json");

  private final String directory;

  StoredKind(String directory) {
    this.directory = directory;
  }

  /// The directory the kind's files are written directly in, relative to the site directory, with
  /// `/` separators.
  public String directory() {
    return ".ae/" + directory;
  }

  /// The directory relative to the world root.
  public String directory(WorldView layout) {
    return StorePaths.world(layout).directory(this);
  }

  String directoryName() {
    return directory;
  }

  /// The name of a stored file of this kind: its digest followed by `.json`.
  public String fileName(String digest) {
    return digest + EXTENSION;
  }

  /// Whether a name is that of a stored file, so that a stray entry beside the stored files does
  /// not count as one.
  public static boolean isFileName(String name) {
    return FILE_NAME.matcher(name).matches();
  }

  /// Whether the world has a file named as one of this kind. It opens none and stops at the first,
  /// since a directory can hold thousands. A directory that may not be read holds none.
  public boolean isStored(WorldView layout) throws IOException {
    Path stored = layout.root().resolve(directory(layout));
    if (!Files.isDirectory(stored) || !Files.isReadable(stored)) return false;
    try (DirectoryStream<Path> entries = Files.newDirectoryStream(stored)) {
      for (Path entry : entries) {
        if (isFileName(entry.getFileName().toString())) return true;
      }
      return false;
    } catch (DirectoryIteratorException failure) {
      throw failure.getCause();
    }
  }

  /// The path of a stored file of this kind, relative to the site directory.
  public String path(String digest) {
    return directory() + "/" + fileName(digest);
  }
}
