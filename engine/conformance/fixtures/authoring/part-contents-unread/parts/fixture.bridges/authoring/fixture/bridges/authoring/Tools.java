package fixture.bridges.authoring;

import java.io.File;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// Names `java.io.File`, which the allow-list does not give, so the scan would refuse this class if
/// the registry read the part.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    Object file = File.class;
  }
}
