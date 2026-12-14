package fixture.inherited.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

public abstract class Base implements Authoring {
  protected Base() {}

  @Override
  public void register(AuthoringRegistry registry) {}
}
