package org.assemblyengine.engine.solve;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.solve.CapturedSolverInputs.PhysicalCheck;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The read-only world and registry of one retained planning selection.
public interface CapturedWorld {
  /// Available without indexing the snapshot or opening the ownership store.
  default Optional<String> snapshotDimension() {
    return Optional.empty();
  }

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

  /// Which block states a kit may hold under the selected registry and the block packs, available
  /// even without a selected snapshot.
  default Optional<KitBlocks> kitBlocks() {
    return Optional.empty();
  }

  /// The judgment a kit's blocks get, asked of a state in place of a kit file.
  @FunctionalInterface
  interface KitBlocks {
    /// Whether a kit that writes the state, with the properties it has and no other, gets no
    /// finding for it.
    boolean takes(BlockState state);
  }

  /// The physical check when this world has the captured inputs needed for replay.
  default Optional<PhysicalCheck> physicalCheck() {
    return Optional.empty();
  }

  /// The blocks of the snapshot that elements of the design wrote, as the receipts and the
  /// ownership index of the site say, or empty without a snapshot. The store is read at the first
  /// question asked of the result, which keeps what it reads.
  ///
  /// @param site the directory of the site
  /// @param elements the names of the elements to answer for
  default Optional<BuiltCells> builtCells(Path site, Set<String> elements) {
    return Optional.empty();
  }

  /// The same captured cells, using the world's shared ownership and the assembly's local names.
  default Optional<BuiltCells> builtCells(WorldView layout, Set<String> elements) {
    return Optional.empty();
  }

  /// The original states of the site's dimension, unknown without a matching snapshot.
  default OriginalBlocks.History originalHistory(Path site, String dimension) {
    throw new UnsupportedOperationException("the capture has no original block history");
  }

  /// The first blocks proven by the world's receipts, including retained original history.
  default OriginalBlocks.History originalHistory(WorldView layout, String dimension) {
    throw new UnsupportedOperationException("the capture has no original block history");
  }

  /// What the store of a site says of the cells of the snapshot: which element wrote the block that
  /// each still holds, and what each held before the design built there.
  interface BuiltCells {
    /// All the target's qualifying writes, including a distinct answer without a snapshot.
    default WholeOwnership whole(String target) {
      return WholeOwnership.withoutSnapshot(target);
    }

    /// A refusal before the store opens still names the target in its assembly.
    default WholeOwnership whole(String target, String identity) {
      var answer = whole(target);
      if (answer.saved() instanceof WholeOwnership.Unavailable unavailable
          && unavailable.reason() == WholeOwnership.Reason.NO_SNAPSHOT)
        return WholeOwnership.withoutSnapshot(identity);
      return answer;
    }

    /// Planning can distinguish an addition by the saved solution from other gains.
    default boolean matchesWhole(String target, WholeOwnership.Saved saved) {
      return saved.equals(whole(target).saved());
    }

    /// The history shared by saved solves in a planning pass.
    default OriginalBlocks.History originalHistory() {
      throw new IllegalStateException("no original block history in this compile");
    }

    /// The element that wrote the block at each position, with no entry for a position that none of
    /// the elements answers for, or empty when the store cannot be judged.
    Optional<Map<Position, String>> writers(Collection<Position> positions);

    /// What each position held before the design built there, with no entry for a position of which
    /// the store says nothing, or empty when the store cannot be judged.
    Optional<Map<Position, BlockState>> firstBlocks(Collection<Position> positions);

    /// Whether each cell still has the first block it was said to have, or holds it with no element
    /// owning the cell, or empty when the store cannot be judged.
    Optional<Boolean> stillFirst(Map<Position, BlockState> told);

    /// The answers without a snapshot, where no cell is anybody's and the design knows of no first
    /// block.
    static BuiltCells none() {
      return new BuiltCells() {
        @Override
        public Optional<Map<Position, String>> writers(Collection<Position> positions) {
          return Optional.of(Map.of());
        }

        @Override
        public Optional<Map<Position, BlockState>> firstBlocks(Collection<Position> positions) {
          return Optional.of(Map.of());
        }

        @Override
        public Optional<Boolean> stillFirst(Map<Position, BlockState> told) {
          return Optional.of(told.isEmpty());
        }
      };
    }
  }

  /// Describes an unknown cell identically for all authoring reads.
  static IllegalStateException unknown(int x, int y, int z) {
    return new IllegalStateException("Unknown cell at " + x + "," + y + "," + z);
  }
}
