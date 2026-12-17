package org.assemblyengine.engine.editor;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/// The design cells of a compile, worked out the first time they are asked for and kept after, so a
/// compile that nobody asks for scene cells of never pays for them. It is safe to ask from several
/// threads: the cells are worked out once. Once they are, the computation supplier is released.
/// When it captured a recipe, that recipe remains available through `recipe()`.
public final class LazyDesign {
  // Exactly one of these is set; the lock is the monitor of this object. The constructors write
  // them under the monitor too, so a thread that is handed the design without synchronization
  // still sees the one that was set when it takes the monitor in `get`, and never finds both unset.
  private @Nullable Supplier<DesignCells> source;
  private @Nullable DesignCells cells;
  private final @Nullable DesignRecipe recipe;

  /// Design cells that are worked out by `source` when first asked for.
  public LazyDesign(Supplier<DesignCells> source) {
    recipe = source instanceof DesignRecipe captured ? captured : null;
    synchronized (this) {
      this.source = source;
    }
  }

  /// Design cells that are already available.
  private LazyDesign(DesignCells cells) {
    recipe = null;
    synchronized (this) {
      this.cells = cells;
    }
  }

  /// Design cells that are already worked out.
  public static LazyDesign of(DesignCells cells) {
    return new LazyDesign(cells);
  }

  /// The design cells, worked out on the first call. A source that throws is asked again by the
  /// next call.
  public synchronized DesignCells get() {
    DesignCells known = cells;
    Supplier<DesignCells> pending = source;
    if (known == null && pending != null) {
      known = pending.get();
      cells = known;
      source = null;
    }

    return Objects.requireNonNull(known, "the design cells are worked out or have a source");
  }

  /// Whether the cells have been worked out yet, which says what a compile that is kept has cost.
  public synchronized boolean isWorkedOut() {
    return cells != null;
  }

  /// The captured recipe, when this design was created from one.
  public Optional<DesignRecipe> recipe() {
    return Optional.ofNullable(recipe);
  }
}
