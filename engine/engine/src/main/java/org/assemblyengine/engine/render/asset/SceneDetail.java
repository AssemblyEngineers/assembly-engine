package org.assemblyengine.engine.render.asset;

/// How much of each cell a scene tile draws: every quad, or only the quads of the first element of
/// a cell that spans the whole cell, for a tile seen from far away.
public enum SceneDetail {
  /// Detail `0`: every quad of every cell.
  EVERY_QUAD,
  /// Detail `1`: the quads of a cell's first cube-like element, and nothing for a cell with none.
  CUBE_LIKE
}
