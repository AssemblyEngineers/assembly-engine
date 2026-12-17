package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae prune scene` is asked to do.
///
/// @param keep the digests of the tiles and design cells files to keep, each 64 lowercase
///   hexadecimal digits, in the order the command line gave them
/// @param dryRun whether to list the files that would be removed and remove none
public record ScenePruneRequest(List<String> keep, boolean dryRun) {
  /// Copies the list.
  public ScenePruneRequest {
    keep = List.copyOf(keep);
  }
}
