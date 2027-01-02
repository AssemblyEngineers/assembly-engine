package fixture.thrower.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An entry whose `register` fails as one does that calls a method its `ae` does not have.
public final class Registering implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    throw new NoSuchMethodError("quoted-by-the-extension");
  }
}
