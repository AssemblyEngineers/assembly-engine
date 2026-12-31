package org.assemblyengine.engine.plan.cells;

import java.util.List;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The coarse test for foreign designs. Applied evidence comes from ownership by cell, even when
/// the assembly's present bounds have changed or its header is gone.
final class ClaimCandidates {
  /// Direct registry, partner and captured support rules step to a neighbor. Gravity uses the cell
  /// below. The physical flood through the snapshot is a separate check.
  static final int SUPPORT_REACH = 1;

  private ClaimCandidates() {}

  /// Include any assembly that could claim a touched cell or depend directly on it. The caller must
  /// still check the actual contributions and their supports.
  static List<Headers.Assembly> select(
      Headers.Assembly acting, List<Headers.Assembly> headers, List<Position> touched) {
    var cells = new CellTree(touched);
    return headers.stream()
        .filter(header -> !header.name().equals(acting.name()))
        .filter(header -> header.dimension().equals(acting.dimension()))
        .filter(header -> cells.any(widen(header.bounds())))
        .toList();
  }

  /// Clamp the widened interval at the limits of a coordinate instead of wrapping around.
  private static Box widen(Box bounds) {
    var min = bounds.min();
    var max = bounds.max();
    return new Box(
        new Position(lower(min.x()), lower(min.y()), lower(min.z())),
        new Position(upper(max.x()), upper(max.y()), upper(max.z())));
  }

  private static long lower(long coordinate) {
    return Math.max(coordinate, Long.MIN_VALUE + SUPPORT_REACH) - SUPPORT_REACH;
  }

  private static long upper(long coordinate) {
    return Math.min(coordinate, Long.MAX_VALUE - SUPPORT_REACH) + SUPPORT_REACH;
  }
}
