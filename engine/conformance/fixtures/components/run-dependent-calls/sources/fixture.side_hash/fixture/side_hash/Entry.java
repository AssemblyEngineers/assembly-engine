package fixture.side_hash;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.space.Side;

/// The hash code of an enum is its identity hash, and the class file names the enum.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Side.values()[0].hashCode();
  }
}
