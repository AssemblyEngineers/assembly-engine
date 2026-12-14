package org.assemblyengine.engine.core;

/// A broken invariant in the engine itself, never a problem in a design: a problem in a design is a
/// finding. It ends the run, and the command line reports it as an engine fault.
public final class EngineFault extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  private final String invariant;

  /// Creates a fault naming the invariant that broke, in lowercase words joined by hyphens.
  public EngineFault(String invariant, String message) {
    super(message);
    this.invariant = invariant;
  }

  /// Creates a fault naming the invariant and preserving its cause.
  public EngineFault(String invariant, String message, Throwable cause) {
    super(message, cause);
    this.invariant = invariant;
  }

  /// The invariant that broke.
  public String invariant() {
    return invariant;
  }
}
