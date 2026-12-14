package fixture.gate_link.api;

import fixture.gate_ground.api.Ground;

/// The reach of a pier, worked out from the ground of the component this one requires.
public final class Link {
  private Link() {}

  public static long reach(long height) {
    return Ground.sill() + height;
  }
}
