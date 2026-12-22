package org.assemblyengine.engine.plan.lower;

import java.math.BigInteger;

/// The slope band of a line by how far it rises and runs, which picks among the four blocks of a
/// brace.
enum SlopeBand {
  FLAT,
  GENTLE,
  DIAGONAL,
  STEEP;

  /// The band of a rise over a run, neither below 0: flat with no rise, gentle below half a cell a
  /// cell, diagonal up to two cells a cell and steep above that, which includes straight up.
  static SlopeBand of(BigInteger rise, BigInteger run) {
    if (rise.signum() == 0) {
      return FLAT;
    }
    if (rise.shiftLeft(1).compareTo(run) < 0) {
      return GENTLE;
    }
    return rise.compareTo(run.shiftLeft(1)) <= 0 ? DIAGONAL : STEEP;
  }
}
