package fixture.array_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    int[] values = new int[1];
    values.toString();
    values.clone();
  }
}
