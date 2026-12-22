package org.assemblyengine.engine.solve;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;

/// The read-only world and registry of one retained planning selection.
public interface CapturedWorld {
  /// A known block and an exact assignment of its properties.
  record State(String block, Map<String, String> properties) {
    /// Keeps the captured state independent of the map supplied by the caller.
    public State {
      Objects.requireNonNull(block);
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

  /// The selected registry's default states, available even without a selected snapshot.
  default Optional<BlockDefaults> blockDefaults() {
    return Optional.empty();
  }

  /// An immutable lookup in a selected registry.
  @FunctionalInterface
  interface BlockDefaults {
    /// Returns every default property of the registered block, or empty for an unknown id.
    Optional<State> state(String block);
  }

  /// The lowering of forms under the selected registry, available even without a selected snapshot.
  default Optional<FormLowering> formLowering() {
    return Optional.empty();
  }

  /// The reading of kits under the selected registry, from a world that already holds it parsed, so
  /// that a solve does not parse the dump again for its kits.
  default Optional<CapturedKits> kits() {
    return Optional.empty();
  }

  /// The physical check when this world has the captured inputs needed for replay.
  default Optional<PhysicalCheck> physicalCheck() {
    return Optional.empty();
  }

  /// Describes an unknown cell identically for all authoring reads.
  static IllegalStateException unknown(int x, int y, int z) {
    return new IllegalStateException("Unknown cell at " + x + "," + y + "," + z);
  }
}
