package org.assemblyengine.engine.render.scene;

import java.util.Optional;

/// The cells of one layer of a scene: the world as a stored snapshot gives it, or the design cells
/// of a compile. A cell with no item has no content, or lies outside the layer's cells, and hides
/// nothing.
public interface SceneLayer {
  /// What the layer holds at a cell, or nothing.
  Optional<SceneItem> at(int x, int y, int z);

  /// Visits every cell of the columns of a tile that holds an item, in ascending y, then z, then x.
  /// The columns of tile `(tx, tz)` are those with x from `64 * tx` to `64 * tx + 63` and z from
  /// `64 * tz` to `64 * tz + 63`.
  void cells(int tx, int tz, Visitor visitor);

  /// Receives the cells of a tile's columns.
  @FunctionalInterface
  interface Visitor {
    /// One cell and what the layer holds there.
    void visit(int x, int y, int z, SceneItem item);
  }
}
