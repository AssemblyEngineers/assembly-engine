package org.assemblyengine.engine.command;

import java.util.List;
import java.util.Optional;

/// The records retired, their acceptance file if any, and the shared cells left intact.
public record DriftAccepted(long accepted, Optional<String> acceptance, List<String> blocked) {
  /// Ordinary acceptance has no shared cells.
  public DriftAccepted(long accepted, Optional<String> acceptance) {
    this(accepted, acceptance, List.of());
  }

  public DriftAccepted {
    blocked = List.copyOf(blocked);
  }
}
