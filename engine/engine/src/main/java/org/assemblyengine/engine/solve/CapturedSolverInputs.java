package org.assemblyengine.engine.solve;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.space.Position;

/// One generation's authoring parts and the captured world and physical check it reads.
public record CapturedSolverInputs(
    List<LockedComponent> parts,
    CapturedWorld world,
    Function<List<Cell>, List<Cell>> stranded,
    Map<ReferencePlace.Target, ReferencePlace> calculations) {
  /// Copies the retained part list.
  public CapturedSolverInputs {
    parts = List.copyOf(parts);
    calculations = Map.copyOf(calculations);
  }

  /// A capture with no reference places.
  public CapturedSolverInputs(
      List<LockedComponent> parts, CapturedWorld world, Function<List<Cell>, List<Cell>> stranded) {
    this(parts, world, stranded, Map.of());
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
  public record Cell(long x, long y, long z) {
    // A large edit keys a map by all its cells. With a record's own hash, the cells of a solid
    // volume share codes in one dense range. `Map.copyOf` then takes time in the square of their
    // number.
    @Override
    public int hashCode() {
      return new Position(x, y, z).hashCode();
    }
  }
}
