package fixture.user;

import fixture.helper.api.Loaders;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Registry;

/// Names `Loaders` of `fixture.helper`, which this reaches through `fixture.relay`, with a class
/// literal. Its own classes name nothing the allow-list refuses, so it has no finding, although the
/// class it names has one. The class is compiled from a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object loaders = Loaders.class;
  }
}
