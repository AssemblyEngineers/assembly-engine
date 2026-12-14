package fixture.checked;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  public Entry() throws Exception {
    throw new Exception("thrown while constructing");
  }

  @Override
  public void register(Registry registry) {}
}
