package org.assemblyengine.engine.render.asset;

import java.util.List;

/// A model a block state selects, with the elements it draws and how the block state file turns it.
///
/// @param model the model's resource in its full `ns:path` form
/// @param orientation the `x`, `y` and `uvlock` of the variant or the `apply` that selected it
/// @param elements the elements of the first model up the chain that has any, never empty, with
///   every face's texture resolved to an entry of the archive
public record SelectedModel(String model, Orientation orientation, List<ModelElement> elements) {
  /// Copies the elements.
  public SelectedModel {
    elements = List.copyOf(elements);
  }
}
