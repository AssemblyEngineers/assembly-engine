package org.assemblyengine.engine.plan;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.OriginalBlocks;
import org.assemblyengine.engine.solve.WholeOwnership;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The answers of a store, as a solve and the check of a saved one ask for them.
record StoreCells(
    ElementWrites store, Supplier<OriginalBlocks.History> originals, Supplier<String> model)
    implements CapturedWorld.BuiltCells {
  /// Captures and guarded reviews compare exact observations without an apply exemption.
  StoreCells(ElementWrites store, Supplier<OriginalBlocks.History> originals) {
    this(store, originals, () -> "");
  }

  @Override
  public WholeOwnership whole(String target) {
    return store.whole(target);
  }

  @Override
  public boolean matchesWhole(String target, WholeOwnership.Saved saved) {
    return store.matchesWhole(target, saved, model);
  }

  @Override
  public OriginalBlocks.History originalHistory() {
    return originals.get();
  }

  @Override
  public Optional<Map<Position, String>> writers(Collection<Position> positions) {
    return store.writers(positions);
  }

  @Override
  public Optional<Map<Position, BlockState>> firstBlocks(Collection<Position> positions) {
    return store.firstBlocks(positions);
  }

  @Override
  public Optional<Boolean> stillFirst(Map<Position, BlockState> told) {
    return store.stillFirst(told);
  }
}
