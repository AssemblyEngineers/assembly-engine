package fixture.malformed;

import java.io.File;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {}

  static Class<?> refusedType() {
    return File.class;
  }
}
