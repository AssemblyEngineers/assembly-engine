package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae prune snapshots` is asked to do.
///
/// @param keep the stored snapshots and manifests to keep whatever else is reached, in the order
///   the command line gave them
/// @param abandonFetches whether the journals of interrupted fetches, and the tiles only they list,
///   go too
/// @param dryRun whether to list the files that would be removed and remove none
public record PruneRequest(List<DigestPrefix> keep, boolean abandonFetches, boolean dryRun) {
  /// Copies the list.
  public PruneRequest {
    keep = List.copyOf(keep);
  }
}
