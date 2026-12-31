package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.SortedMap;
import java.util.SortedSet;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.Lowered.Carrying;
import org.assemblyengine.engine.plan.compose.Lowered.GuardedFill;
import org.assemblyengine.engine.plan.lower.CellGeometry.SlotPoints;
import org.assemblyengine.engine.plan.lower.FormResolver.Contribution;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.world.physics.GroundRead;

/// What a list of forms resolves to, before anything says which element gave them. The cell
/// positions and seams are inside the site. Separate flags record contributions beyond the bounds.
///
/// @param cells the winning contribution to each cell, from the bottom up
/// @param takes declarations in form order, including those with no surviving positions
/// @param reads the ground scans the anchors made
record Formed(
    SortedSet<Cause> causes,
    SortedMap<String, Position> marks,
    SortedMap<String, SlotPoints> slots,
    SortedMap<Position, Contribution> cells,
    List<Take> takes,
    boolean outside,
    List<GroundRead> reads,
    SortedSet<Position> seams,
    boolean seamOutside,
    GuardedFill guardedFill,
    Carrying carrying) {
  /// A declaration's positions after role filtering, placement and the element's own ranking.
  record Take(Member member, List<Position> positions) {}
}
