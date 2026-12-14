package fixture.map_entries;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import java.util.Map;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("map_entries")));
  }

  // `entrySet` of `Map` would walk a map that `Map.of` builds in an order a salt decides. The
  // allow-list gives that member of `TreeMap` only.
  static int count() {
    int count = 0;
    for (Map.Entry<String, String> entry : Map.of("a", "b", "c", "d").entrySet()) {
      count = count + 1;
    }
    return count;
  }
}
