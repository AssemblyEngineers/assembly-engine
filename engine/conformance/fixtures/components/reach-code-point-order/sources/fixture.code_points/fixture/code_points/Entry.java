package fixture.code_points;

import java.io.File;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}
}

final class Ａ {
  static Class<?> refusedType() {
    return File.class;
  }
}

final class 𐐀 {
  static Class<?> refusedType() {
    return System.class;
  }

  @Override
  public int hashCode() {
    return 0;
  }
}
