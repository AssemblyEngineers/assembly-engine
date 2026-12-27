package fixture.reuse.authoring;

import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// A second release of the same component with a different answer.
public final class Second implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Entry.register(registry, (byte) 2);
  }
}
