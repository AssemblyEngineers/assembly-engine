package fixture.own_text;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// A class that declares its own text is refused the call all the same, which a scan cannot tell
/// from a call that ends in a subclass's or a parent's.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    this.toString();
  }

  @Override
  public String toString() {
    return "entry";
  }
}
