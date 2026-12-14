package org.assemblyengine.engine.plan.cells;

import java.util.Collections;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The cells of the plan that one element owns or co-owns, as a report contributor reads them: a
/// facet over the plan's write and clear cells, each with the block and properties the plan writes
/// there.
///
/// @param cells the cells and what the plan writes in each, from the bottom up
record PlannedFacet(SortedMap<Position, BlockState> cells) implements Facet {
  PlannedFacet {
    cells = Collections.unmodifiableSortedMap(new TreeMap<>(cells));
  }

  @Override
  public boolean sets(Position at) {
    return cells.containsKey(Objects.requireNonNull(at, "a facet's cell needs a position"));
  }

  @Override
  public BlockState content(Position at) {
    BlockState content = cells.get(Objects.requireNonNull(at, "a facet's cell needs a position"));
    if (content == null) {
      throw new IllegalArgumentException("the facet does not hold " + at);
    }

    return content;
  }

  @Override
  public boolean isEmpty() {
    return cells.isEmpty();
  }

  @Override
  public Box bounds() {
    return Boxes.around(cells.keySet())
        .orElseThrow(() -> new IllegalStateException("an empty facet has no bounds"));
  }
}
