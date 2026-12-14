package fixture.base.api;

import fixture.base.internal.Hidden;

public final class Beam {
  private Beam() {}

  public static String word() {
    return Hidden.word();
  }
}
