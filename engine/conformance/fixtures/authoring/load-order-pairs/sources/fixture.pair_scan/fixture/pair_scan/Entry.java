package fixture.pair_scan;

import java.io.File;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names `java.io.File`, which the allow-list does not give, so the scan refuses the class whatever
/// the jar's parts are.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object file = File.class;
    registry.elementKind(new ElementKind(new Name("pair_scan")));
  }
}
