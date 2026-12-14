package fixture.right.api;

import fixture.base.api.Grade;

/// Gives the class `Grade` as `fixture.right` gets it, so that a component that reaches
/// `fixture.base` by another chain can compare the two. `Grade` is compiled from a stub that no jar
/// holds.
public final class Via {
  private Via() {}

  public static Class<?> grade() {
    return Grade.class;
  }
}
