package org.assemblyengine.engine.core;

import java.util.Map;
import java.util.Optional;

/// The read-only world of one retained snapshot selection.
public interface CapturedWorld {
  /// A known block and its exact stored properties.
  record State(String block, Map<String, String> properties) {
    /// Retains the immutable properties of the captured cell.
    public State {
      properties = Map.copyOf(properties);
    }
  }

  /// Returns a known block or throws when the cell is unknown.
  String block(int x, int y, int z);

  /// Returns exactly the block state of a known cell, or empty for an unknown cell.
  Optional<State> state(int x, int y, int z);

  /// Returns block entity presence for a known cell, or empty for an unknown cell.
  Optional<Boolean> entity(int x, int y, int z);

  /// Returns the stored biome id, or empty when no captured biome covers the position.
  Optional<String> biome(int x, int y, int z);

  /// Describes an unknown cell identically for all authoring reads.
  static IllegalStateException unknown(int x, int y, int z) {
    return new IllegalStateException("Unknown cell at " + x + "," + y + "," + z);
  }
}
