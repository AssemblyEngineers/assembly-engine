package fixture.unbuilt;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  public Entry() {
    throw new AssertionError("thrown while constructing");
  }

  @Override
  public void register(Registry registry) {}
}
