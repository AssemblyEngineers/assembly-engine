package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/// One generation's authoring parts and the captured world and physical check it reads.
public record CapturedSolverInputs(
    List<LockedComponent> parts, CapturedWorld world, Function<List<Cell>, List<Cell>> stranded) {
  /// Copies the retained part list.
  public CapturedSolverInputs {
    parts = List.copyOf(parts);
  }

  /// A legacy capture can still answer its original check without the inputs for replacements.
  public PhysicalCheck physicalCheck() {
    return (removed, replacements) -> {
      if (replacements.isEmpty()) return stranded.apply(removed);
      return world
          .physicalCheck()
          .orElseThrow(
              () -> new UnsupportedOperationException("Replacement queries are not supported"))
          .stranded(removed, replacements);
    };
  }

  /// Evaluates the complete edit in one captured world.
  @FunctionalInterface
  public interface PhysicalCheck {
    /// Evaluates the final states together, retaining the captured world for the before checks.
    List<Cell> stranded(List<Cell> removed, Map<Cell, CapturedWorld.State> replacements);
  }

  /// Coordinates of one cell in the captured physical check.
  public record Cell(long x, long y, long z) {}
}
