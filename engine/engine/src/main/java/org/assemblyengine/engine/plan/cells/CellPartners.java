package org.assemblyengine.engine.plan.cells;

import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.world.snapshot.SnapshotView;

/// Both ordinary placement and shared composition must preserve the two halves of a block.
final class CellPartners {
  private final Registry registry;
  private final SnapshotView snapshot;

  /// Use the same registry and snapshot for changed and untouched cells.
  CellPartners(Registry registry, SnapshotView snapshot) {
    this.registry = registry;
    this.snapshot = snapshot;
  }

  /// A half must have a matching opposite half. Replacing one can also strand the other half of a
  /// block held in the snapshot, even when the other position has no write.
  boolean leavesHalf(
      Position at, Content from, Content to, Function<Position, Optional<Content>> changed) {
    var sets = partnerOf(to);
    if (sets.isPresent()) {
      var direction = sets.orElseThrow();
      var next = CellPrediction.step(at, direction);
      var holds = changed.apply(next).or(() -> snapshot.read(next));
      if (holds.filter(other -> isOtherHalf(to, direction, other)).isEmpty()) return true;
    }
    var took = partnerOf(from);
    if (took.isEmpty()) return false;
    var toward = took.orElseThrow();
    var next = CellPrediction.step(at, toward);
    if (changed.apply(next).isPresent()) return false;
    return snapshot
        .read(next)
        .filter(stays -> isOtherHalf(from, toward, stays))
        .filter(stays -> !isOtherHalf(stays, CellPrediction.opposite(toward), to))
        .isPresent();
  }

  /// Include reads of partners of existing blocks.
  Optional<Position> snapshotPartner(Position at) {
    return snapshot.read(at).flatMap(content -> partner(at, content));
  }

  /// A restored original can have a different partner and support from the current block.
  void originalDependencies(Position at, Content content, Set<Position> next) {
    partner(at, content).ifPresent(next::add);
    support(registry, at, content).ifPresent(next::add);
  }

  private Optional<Position> partner(Position at, Content content) {
    return partnerOf(content).map(direction -> CellPrediction.step(at, direction));
  }

  /// Resolve the physical support for the actual state, including its chosen properties.
  static Optional<Position> support(Registry registry, Position at, Content content) {
    var family = registry.blocks().get(content.block());
    return family == null
        ? Optional.empty()
        : family
            .traits()
            .supportOf(content.properties())
            .map(side -> CellPrediction.step(at, side));
  }

  /// The direction from a content to the cell of its other half, if it is a half.
  private Optional<Registry.Direction> partnerOf(Content content) {
    return partnerOf(registry, content);
  }

  /// The transaction order depends on visible halves in the checked registry.
  static Optional<Registry.Direction> partnerOf(Registry registry, Content content) {
    var family = registry.blocks().get(content.block());
    return family == null ? Optional.empty() : family.traits().partnerOf(content.properties());
  }

  /// A partner has the same block and points back to this half.
  private boolean isOtherHalf(Content half, Registry.Direction direction, Content other) {
    return other.block().equals(half.block())
        && partnerOf(other).filter(CellPrediction.opposite(direction)::equals).isPresent();
  }
}
