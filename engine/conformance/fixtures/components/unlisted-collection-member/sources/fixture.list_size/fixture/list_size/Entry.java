package fixture.list_size;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    List<String> values = List.of("a");
    registry.elementKind(new ElementKind(new Name("size_" + values.size() + values.get(0))));
  }
}
