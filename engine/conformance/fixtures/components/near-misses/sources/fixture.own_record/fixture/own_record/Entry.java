package fixture.own_record;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("own_record")));
  }

  // A record extends `java.lang.Record`, which the allow-list does not give.
  record Cell(long x, long z) {}
}
