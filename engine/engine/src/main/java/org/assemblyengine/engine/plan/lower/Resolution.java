package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.SortedSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered.Carrying;
import org.assemblyengine.engine.plan.compose.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundRead;

/// An element's resolved marks, slots, cell contributions and seams. The cell positions and seams
/// are inside the site. Separate flags record contributions that extend beyond the bounds.
///
/// @param cells the winning contributions under the element's owned roles
/// @param takes declarations on the owned pass, with their targets resolved on the taker
/// @param readCells the cells visible to ordinary facets. A second pass can include roles omitted
///   by an `owns` block.
/// @param reads ground scans retained for dependency discovery and rechecking
record Resolution(
    SortedSet<Cause> causes,
    SortedMap<String, Position> marks,
    SortedMap<String, SlotPoints> slots,
    SortedMap<Position, SetCell> cells,
    List<Take> takes,
    SortedMap<Position, SetCell> readCells,
    boolean outside,
    List<GroundRead> reads,
    SortedSet<Position> seams,
    boolean seamOutside,
    GuardedFill guardedFill,
    Carrying carrying) {
  /// An empty target denotes an invalid declaration. Setter presence is checked only at placement.
  record Take(Member member, Optional<String> target, List<Position> positions) {}

  /// Geometry is usable during settlement when there are no causes or the only causes are terminal
  /// failures. An invalid terminal still withholds the element's final cells.
  boolean resolved() {
    return causes.stream()
        .allMatch(cause -> cause == Cause.TERMINAL_OUTSIDE || cause == Cause.TERMINAL_INWARD);
  }
}
