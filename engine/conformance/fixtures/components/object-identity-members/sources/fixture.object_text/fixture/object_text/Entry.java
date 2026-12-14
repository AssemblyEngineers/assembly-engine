package fixture.object_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    String text = new Object().toString();
    registry.elementKind(new ElementKind(new Name("text_" + (text == null ? 0 : 1))));
  }
}
