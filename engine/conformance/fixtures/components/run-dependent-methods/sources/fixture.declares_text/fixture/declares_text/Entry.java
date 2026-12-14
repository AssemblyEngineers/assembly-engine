package fixture.declares_text;

import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Learns the order of a hash map of identity-hash keys from the text of the map, which an error
/// built from the map reads key by key through each key's own text, naming nothing the allow-list
/// does not give.
public final class Entry implements Component {
  private static String order = "";

  private final int id;

  public Entry() {
    this(0);
  }

  private Entry(int id) {
    this.id = id;
  }

  @Override
  public void register(Registry registry) {
    order = "";
    new AssertionError(
        Map.of(
            new Entry(1),
            "a",
            new Entry(2),
            "a",
            new Entry(3),
            "a",
            new Entry(4),
            "a",
            new Entry(5),
            "a",
            new Entry(6),
            "a"));
    registry.elementKind(new ElementKind(new Name("order_" + order)));
  }

  @Override
  public String toString() {
    order += id;
    return "entry";
  }
}
