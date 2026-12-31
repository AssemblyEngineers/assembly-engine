package org.assemblyengine.engine.store;

import org.assemblyengine.engine.layout.WorldView;

/// One store namespace for the entire operation, including locks, tiles and resumed fetches.
public record StorePaths(String base) {
  public static final StorePaths SITE = new StorePaths(".ae");

  /// Resolve the snapshot namespace of the opened world.
  public static StorePaths world(WorldView layout) {
    return new StorePaths(layout.store().getFileName().toString());
  }

  String directory(StoredKind kind) {
    return base + "/" + kind.directoryName();
  }

  /// Directory of individual snapshots.
  public String snapshots() {
    return directory(StoredKind.SNAPSHOT);
  }

  /// Directory of manifests retaining snapshot tiles.
  public String manifests() {
    return base + "/manifests";
  }

  /// Directory of unfinished fetches retaining their completed tiles.
  public String fetches() {
    return base + "/fetches";
  }

  String snapshot(String digest) {
    return snapshots() + "/" + StoredKind.SNAPSHOT.fileName(digest);
  }

  String journal(String digest) {
    return fetches() + "/" + digest + ".json";
  }
}
