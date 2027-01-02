package org.assemblyengine.cli;

import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.ScalarText;

/// Turns what a command threw into the fault its failure reports. An engine fault is an unchecked
/// exception naming the broken invariant, and an I/O failure reaches the command boundary with its
/// path.
final class Faults {
  private Faults() {}

  /// The fault for an exception. An exception that is not the engine's own fault type is still an
  /// engine fault, named by its class, because it means a bug rather than a problem in a design. A
  /// component's exception gives its own message, which a fault has to be able to write.
  static Event.Fault of(Throwable thrown) {
    Optional<Event.Fault> full = FullHeap.fault(thrown);
    if (full.isPresent()) return full.orElseThrow();

    String message = ScalarText.replaced(Objects.requireNonNullElse(thrown.getMessage(), ""));
    return switch (thrown) {
      case EngineIoException io -> new Event.Fault.Io(io.path(), message, io.missing());
      case EngineFault fault -> new Event.Fault.Engine(fault.invariant(), message);
      default -> new Event.Fault.Engine(thrown.getClass().getSimpleName(), message);
    };
  }
}
