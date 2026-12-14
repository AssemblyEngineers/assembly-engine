package fixture.helper.api;

/// Calls `Class.getClassLoader`, which the allow-list does not give, so the finding is the jar of
/// this class, and not of a component that reaches it.
public final class Loaders {
  private Loaders() {}

  public static Object of(Class<?> type) {
    return type.getClassLoader();
  }
}
