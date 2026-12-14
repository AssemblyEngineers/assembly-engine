package fixture.lender.api;

public final class Loaders {
  private Loaders() {}

  public static Object loaderOf(Class<?> type) {
    return type.getClassLoader();
  }

  public static Object resource(Object loader, String name) {
    return ((ClassLoader) loader).getResource(name);
  }
}
