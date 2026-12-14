package org.assemblyengine.engine.core;

import java.util.List;
import java.util.function.Function;

/// One generation's authoring parts and the captured world and physical check it reads.
public record CapturedSolverInputs(
    List<LockedComponent> parts, CapturedWorld world, Function<List<Cell>, List<Cell>> stranded) {
  /// Copies the retained part list.
  public CapturedSolverInputs {
    parts = List.copyOf(parts);
  }

  /// Coordinates of one cell in the captured physical check.
  public record Cell(long x, long y, long z) {}
}
