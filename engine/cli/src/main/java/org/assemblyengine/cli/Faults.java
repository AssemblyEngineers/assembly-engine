package org.assemblyengine.cli;

import java.util.Objects;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;

/// Turns what a command threw into the fault its failure reports. An engine fault is an unchecked
/// exception naming the broken invariant, and an I/O failure reaches the command boundary with its
/// path.
final class Faults {
  private Faults() {}

  /// The fault for an exception. An exception that is not the engine's own fault type is still an
  /// engine fault, named by its class, because it means a bug rather than a problem in a design.
  static Event.Fault of(Throwable thrown) {
    String message = Objects.requireNonNullElse(thrown.getMessage(), "");
    return switch (thrown) {
      case EngineIoException io -> new Event.Fault.Io(io.path(), message);
      case EngineFault fault -> new Event.Fault.Engine(fault.invariant(), message);
      default -> new Event.Fault.Engine(thrown.getClass().getSimpleName(), message);
    };
  }
}
