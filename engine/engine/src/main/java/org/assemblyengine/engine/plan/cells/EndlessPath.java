package org.assemblyengine.engine.plan.cells;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.engine.plan.compose.Composition;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.WorldFaults;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.SnapshotView;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// The world of a cross-section on an endless straight level path that runs east, as a prediction
/// reads it. Every cell along the path through a cell holds what that cell holds, and a cell that
/// no block of the section is set to is air. No stored world is under it.
///
/// Leaf distance needs no rule of its own here: a path to a log that steps along the run reaches a
/// copy of where it was, so the shortest one never does, and no distance is read from a neighbor's.
final class EndlessPath {
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  private EndlessPath() {}

  /// The states of `DesignRecipe.endless`.
  static Map<Position, BlockState> planned(
      Registry registry, FamilyDeclarations families, Map<Position, BlockState> section) {
    var known = new TreeMap<Position, Content>();
    section.forEach(
        (at, block) -> stated(registry, block).ifPresent(content -> known.put(at, content)));
    var prediction =
        new CellPrediction(
            registry,
            families,
            nowhere(),
            at -> {
              var across = new Position(0, at.y(), at.z());
              // A block the dump cannot state is set but unknown, which is not air.
              return section.containsKey(across)
                  ? Optional.ofNullable(known.get(across))
                  : Optional.of(AIR);
            });

    var planned = new TreeMap<Position, BlockState>();
    section.forEach((at, block) -> {
      Content set = known.get(at);
      if (set == null) {
        planned.put(at, block);
        return;
      }

      Content content = prediction.planned(at, set);
      planned.put(at, new BlockState(content.block(), content.properties()));
    });

    return planned;
  }

  /// The registry default state of a block with its written properties over it, or none when the
  /// dump does not list the block or does not give it one of them.
  private static Optional<Content> stated(Registry registry, BlockState block) {
    Registry.Family family = registry.blocks().get(block.block());
    if (family == null || !Composition.valid(block.properties(), family.states())) {
      return Optional.empty();
    }

    var properties = new TreeMap<>(family.states().defaults());
    properties.putAll(block.properties());

    return Optional.of(new Content.Plain(block.block(), properties));
  }

  /// A view that knows no cell, so no rule reads the world a design was captured over.
  private static SnapshotView nowhere() {
    var chunk = new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNGENERATED);
    return WorldFaults.view(
        new StoredSnapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk)));
  }
}
