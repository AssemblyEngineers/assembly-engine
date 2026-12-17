package org.assemblyengine.engine.command;

import java.util.List;

/// What `ae prune scene` removed from the scene store, or with a dry run what it would have
/// removed, in ascending code point order of path.
///
/// @param dryRun whether the files were only listed and none was removed
/// @param paths each file relative to the site directory, with `/` between names
public record ScenePruned(boolean dryRun, List<String> paths) {
  /// Copies the list.
  public ScenePruned {
    paths = List.copyOf(paths);
  }
}
