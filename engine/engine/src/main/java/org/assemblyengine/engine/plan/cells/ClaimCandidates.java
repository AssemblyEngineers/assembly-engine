package org.assemblyengine.engine.plan.cells;

import java.util.List;
import org.assemblyengine.engine.language.Headers;
import org.assemblyengine.engine.plan.core.DirectSupport;
import org.assemblyengine.engine.space.CellTree;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The coarse test for foreign designs. Applied evidence comes from ownership by cell, even when
/// the assembly's present bounds have changed or its header is gone.
final class ClaimCandidates {
  private ClaimCandidates() {}

  /// Include any assembly that could claim a touched cell or depend directly on it. The caller must
  /// still check the actual contributions and their supports.
  static List<Headers.Assembly> select(
      Headers.Assembly acting, List<Headers.Assembly> headers, List<Position> touched) {
    var cells = new CellTree(touched);
    return headers.stream().filter(header -> includes(acting, header, cells)).toList();
  }

  static boolean includes(Headers.Assembly acting, Headers.Assembly header, CellTree cells) {
    return !header.name().equals(acting.name())
        && header.dimension().equals(acting.dimension())
        && cells.any(widen(header.bounds()));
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
    return Math.max(coordinate, Long.MIN_VALUE + DirectSupport.REACH) - DirectSupport.REACH;
  }

  private static long upper(long coordinate) {
    return Math.min(coordinate, Long.MAX_VALUE - DirectSupport.REACH) + DirectSupport.REACH;
  }
}
