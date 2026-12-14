package fixture.helper.api;

public final class Classes {
  private Classes() {}

  public static Class<?> of(Object o) {
    return o.getClass();
  }
}
