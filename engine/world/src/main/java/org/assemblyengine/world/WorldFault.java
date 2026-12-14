package org.assemblyengine.world;

/// A broken invariant of the world module itself, never a problem in a design or a world. The
/// module cannot name the engine's fault type, so it throws its own, and the engine turns it into
/// its fault with the same invariant and message.
public final class WorldFault extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  private final String invariant;

  /// Creates a fault naming the invariant that broke, in lowercase words joined by hyphens.
  public WorldFault(String invariant, String message) {
    super(message);
    this.invariant = invariant;
  }

  /// The invariant that broke.
  public String invariant() {
    return invariant;
  }
}
