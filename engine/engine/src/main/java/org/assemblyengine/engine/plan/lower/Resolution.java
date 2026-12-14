package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.core.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.core.Lowered.SetCell;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundRead;

/// One resolution of an element: its causes of `AE3003`, the position of each of its marks, the
/// points of each of its slots, what it sets each of its set cells inside the bounds to, whether a
/// set cell lies outside them, the reads of its `Anchor.GroundBelow` anchors, and the seam cells of
/// its sweeps and terminals inside the bounds and whether one lies outside them. The read cells are
/// what it would set were every role its own, which only a facet reads: the same map as the cells
/// for an element that owns every role it emits.
record Resolution(
    SortedSet<Cause> causes,
    SortedMap<String, Position> marks,
    SortedMap<String, SlotPoints> slots,
    SortedMap<Position, SetCell> cells,
    SortedMap<Position, SetCell> readCells,
    boolean outside,
    List<GroundRead> reads,
    SortedSet<Position> seams,
    boolean seamOutside,
    GuardedFill guardedFill) {
  /// Whether the forms resolved: there is no cause, or only one a terminal gives. An element whose
  /// forms resolved sets its cells for the elements beside it, whatever finding it gets afterward,
  /// and a terminal's cause is such a finding.
  boolean resolved() {
    return causes.stream()
        .allMatch(cause -> cause == Cause.TERMINAL_OUTSIDE || cause == Cause.TERMINAL_INWARD);
  }
}
