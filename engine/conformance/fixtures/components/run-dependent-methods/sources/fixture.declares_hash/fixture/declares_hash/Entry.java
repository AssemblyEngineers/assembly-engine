package fixture.declares_hash;

import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Learns which key a hash map's iteration reaches first, which a salt decides for each run, naming
/// nothing the allow-list does not give.
public final class Entry implements Component {
  private static int first;

  private final int key;

  public Entry() {
    this(0);
  }

  private Entry(int key) {
    this.key = key;
  }

  @Override
  public void register(Registry registry) {
    Object one = Map.of(new Entry(1), "a", new Entry(2), "b", new Entry(3), "c", new Entry(4), "d");
    Object two = Map.of(new Entry(1), "a", new Entry(2), "b", new Entry(3), "c", new Entry(4), "d");
    first = 0;
    one.equals(two);
    registry.elementKind(new ElementKind(new Name("first_" + first)));
  }

  @Override
  public int hashCode() {
    if (first == 0) {
      first = key;
    }
    return key;
  }
}
