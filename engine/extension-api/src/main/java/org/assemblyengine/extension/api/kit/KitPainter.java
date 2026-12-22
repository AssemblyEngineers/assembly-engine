package org.assemblyengine.extension.api.kit;

import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// What a component says of a kit's paints: the part it owns each block under, or none to leave the
/// paint's cells out. A kit asks in the order of the cells it builds, once for each cell.
public interface KitPainter {
  /// The part of one cell of a paint.
  ///
  /// @param paint the name of the role or brace that paints the cell
  /// @param block the block to place, already turned in a section and as the kit file writes it in
  ///   a part or a brace
  /// @return the part, or empty to leave the cell out
  Optional<Part> paint(Name paint, BlockState block);
}
