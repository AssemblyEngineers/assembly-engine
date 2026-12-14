package fixture.user;

import fixture.helper.api.Classes;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Asks for the class loader of an object's class, through `Classes` of `fixture.helper`, which
/// this reaches through `fixture.relay`. Its own class names `Class.getClassLoader`, which the
/// allow-list does not give, so the finding is this component's, wherever `Classes` comes from. The
/// class is compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object loader = Classes.of(registry).getClassLoader();
  }
}
