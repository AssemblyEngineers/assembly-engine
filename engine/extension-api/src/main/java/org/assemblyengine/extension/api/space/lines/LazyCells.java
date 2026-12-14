package org.assemblyengine.extension.api.space.lines;

import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.assemblyengine.extension.api.space.Path;

/// The cells of a walked path, walked the first time a cell or the size is asked for, and then all
/// held. A path can be as long as the world, so a caller that may find it reaches too far to use
/// reads it with [Path#visit(long, java.util.function.Predicate)], which holds none, and a path
/// that cannot be laid is refused before any walk.
///
/// The list is unmodifiable, and holds the same cells however many times and from however many
/// threads it is read, since the walk depends on nothing but the path.
final class LazyCells extends AbstractList<Path.Cell> implements RandomAccess {
  private final Supplier<List<Path.Cell>> walk;
  private final AtomicReference<List<Path.Cell>> cells = new AtomicReference<>();

  /// A list of the cells the walk gives.
  ///
  /// @param walk the walk, which gives the same cells each time it is called
  LazyCells(Supplier<List<Path.Cell>> walk) {
    this.walk = walk;
  }

  @Override
  public Path.Cell get(int index) {
    return walked().get(index);
  }

  @Override
  public int size() {
    return walked().size();
  }

  /// The cells, walked on the first call.
  private List<Path.Cell> walked() {
    return cells.updateAndGet(known -> known != null ? known : walk.get());
  }
}
