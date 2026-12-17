package org.assemblyengine.engine.command;

/// Receives each tile of a tiled fetch as it comes to be in the store.
@FunctionalInterface
public interface TileListener {
  /// Called once for each tile, after its file is in the store.
  void reached(TileProgress progress);
}
