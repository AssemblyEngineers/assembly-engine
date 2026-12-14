package fixture.side_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.space.Side;

/// The text of an enum is stable, and a scan does not tell it from any other class's.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Side.values()[0].toString();
  }
}
