package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.extension.api.space.Position;

/// The check verdict and its receipt-selected scope in a shared world.
public record BuildCheck(Verification verdict, Optional<Shared> shared) {
  /// The receipt's assembly and stage, with the current owners of its cells in other assemblies.
  public record Shared(String assembly, OptionalInt stage, List<ForeignCell> foreignCells) {
    public Shared {
      foreignCells = List.copyOf(foreignCells);
    }
  }

  /// A position can have a primary owner and several co-owners.
  public record ForeignCell(Position at, List<String> assemblies) {
    public ForeignCell {
      assemblies = List.copyOf(assemblies);
    }
  }

}
