package org.assemblyengine.engine.editor;

import java.util.function.Supplier;

/// Captured data from which a design can be reconstructed without loading extensions.
public interface DesignRecipe extends Supplier<DesignCells> {
  /// Creates a lazy design backed by this recipe.
  default LazyDesign design() {
    return new LazyDesign(this);
  }
}
