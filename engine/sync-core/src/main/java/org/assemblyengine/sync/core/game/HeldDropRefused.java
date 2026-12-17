package org.assemblyengine.sync.core.game;

/// The game refused a held item entity that [GameAccess#releaseHeldDrops] gave it. The entities of
/// the group before it were added, it was not, and none after it was given to the game, so the core
/// can tell the operator which items were refused rather than only that the handoff broke.
public final class HeldDropRefused extends IllegalStateException {
  private static final long serialVersionUID = 1L;

  private final int added;

  /// A refusal after the game added the first `added` entities of the group.
  ///
  /// @param added how many entities of the group the game added before the one it refused
  public HeldDropRefused(int added) {
    super("the game refused a held item entity after adding " + added + " of its group");
    if (added < 0) {
      throw new IllegalArgumentException("a count of added entities is never negative");
    }
    this.added = added;
  }

  /// How many entities of the group the game added before the one it refused.
  public int added() {
    return added;
  }
}
