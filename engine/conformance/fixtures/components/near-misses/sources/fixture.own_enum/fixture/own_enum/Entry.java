package fixture.own_enum;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("own_enum")));
  }

  // An enum extends `java.lang.Enum`, which the allow-list does not give.
  enum Shade {
    LIGHT,
    DARK
  }
}
