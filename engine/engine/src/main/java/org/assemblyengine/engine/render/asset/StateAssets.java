package org.assemblyengine.engine.render.asset;

import java.util.List;

/// Whether a block state has assets in an archive and, when it does, the models it selects.
public sealed interface StateAssets permits StateAssets.Found, StateAssets.None {
  /// One of the steps of the assets failed, so the cell is drawn as a fallback.
  record None() implements StateAssets {}

  /// All the steps succeeded.
  ///
  /// @param models the selected models, never empty, in the order the block state file selects them
  record Found(List<SelectedModel> models) implements StateAssets {}
}
