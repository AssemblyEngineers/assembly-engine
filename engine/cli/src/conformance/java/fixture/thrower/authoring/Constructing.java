package fixture.thrower.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An entry that cannot be constructed.
public final class Constructing implements Authoring {
  public Constructing() {
    throw new IllegalStateException("quoted-by-the-extension");
  }

  @Override
  public void register(AuthoringRegistry registry) {}
}
