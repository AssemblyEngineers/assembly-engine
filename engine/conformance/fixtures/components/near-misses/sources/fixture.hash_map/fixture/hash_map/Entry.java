package fixture.hash_map;

import java.util.HashMap;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("hash_map")));
  }

  // A map whose order follows the hash codes of its keys, which the allow-list does not give.
  static int size() {
    HashMap<String, String> map = new HashMap<>();
    map.put("a", "b");
    return map.size();
  }
}
