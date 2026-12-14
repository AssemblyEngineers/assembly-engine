package org.assemblyengine.engine.store;

/// The two kinds of stored file, each with its own directory in the site.
public enum StoredKind {
  /// A stored snapshot, from a 200 answer to `GET /v1/snapshot`.
  SNAPSHOT(".ae/snapshots"),
  /// A stored registry dump, from a 200 answer to `GET /v1/registry`.
  REGISTRY(".ae/registry");

  private static final String EXTENSION = ".json";

  private final String directory;

  StoredKind(String directory) {
    this.directory = directory;
  }

  /// The directory the kind's files are written directly in, relative to the site directory, with
  /// `/` separators.
  public String directory() {
    return directory;
  }

  /// The name of a stored file of this kind: its digest followed by `.json`.
  public String fileName(String digest) {
    return digest + EXTENSION;
  }

  /// The path of a stored file of this kind, relative to the site directory.
  public String path(String digest) {
    return directory + "/" + fileName(digest);
  }
}
