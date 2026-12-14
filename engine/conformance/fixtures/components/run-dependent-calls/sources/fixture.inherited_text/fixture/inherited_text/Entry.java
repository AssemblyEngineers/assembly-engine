package fixture.inherited_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    this.toString();
  }
}
