package org.assemblyengine.engine.plan;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.ownership.ElementWrites;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The answers of a store, as a solve and the check of a saved one ask for them.
record StoreCells(ElementWrites store) implements CapturedWorld.BuiltCells {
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
