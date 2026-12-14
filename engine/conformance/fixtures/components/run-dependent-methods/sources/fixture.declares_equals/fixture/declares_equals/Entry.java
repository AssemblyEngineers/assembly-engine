package fixture.declares_equals;

import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Counts the calls a hash map makes when the identity hashes of two keys meet, naming nothing the
/// allow-list does not give.
public final class Entry implements Component {
  private static int probes;

  @Override
  public void register(Registry registry) {
    Map.of(new Entry(), "a", new Entry(), "b", new Entry(), "c", new Entry(), "d");
    registry.elementKind(new ElementKind(new Name("probes_" + probes)));
  }

  @Override
  public boolean equals(Object other) {
    probes++;
    return false;
  }
}
