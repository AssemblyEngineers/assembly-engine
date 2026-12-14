package fixture.gate_ground.api;

/// The height a gate deck's piers stand on, kept in a class of the component at the end of the
/// chain so that the component at the top reaches it only through the closure of its `requires`.
public final class Ground {
  private Ground() {}

  public static long sill() {
    return 0;
  }
}
