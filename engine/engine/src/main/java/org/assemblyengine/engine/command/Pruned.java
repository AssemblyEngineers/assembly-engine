package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae prune snapshots` removed from the snapshot store, or with a dry run what it would have
/// removed, in the order it removes them: manifests, then journals, then the files of
/// `.ae/snapshots/`, each kind in ascending digest order.
///
/// @param dryRun whether the files were only listed and none was removed
/// @param files the files, none when nothing was left to remove
public record Pruned(boolean dryRun, List<File> files) {
  /// Copies the list.
  public Pruned {
    files = List.copyOf(files);
  }

  /// The kinds of file prune removes.
  public enum Kind {
    /// A file of `.ae/manifests/`.
    MANIFEST,
    /// A file of `.ae/fetches/`.
    JOURNAL,
    /// A file of `.ae/snapshots/`, a tile or an untiled snapshot.
    SNAPSHOT
  }

  /// A file prune removes, named by its digest.
  ///
  /// @param kind the directory the file is in
  /// @param digest the 64 hexadecimal digits of its name
  public record File(Kind kind, String digest) {}
}
