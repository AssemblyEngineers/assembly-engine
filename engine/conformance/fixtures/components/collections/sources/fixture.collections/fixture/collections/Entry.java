package fixture.collections;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object[] built = {
      List.of(),
      List.of("a"),
      List.of("a", "b"),
      List.of("a", "b", "c"),
      List.of("a", "b", "c", "d"),
      List.of("a", "b", "c", "d", "e"),
      List.of("a", "b", "c", "d", "e", "f"),
      List.of("a", "b", "c", "d", "e", "f", "g"),
      List.of("a", "b", "c", "d", "e", "f", "g", "h"),
      List.of("a", "b", "c", "d", "e", "f", "g", "h", "i"),
      List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j"),
      List.of("a", "b", "c", "d", "e", "f", "g", "h", "i", "j", "k"),
      Map.of(),
      Map.of("a", "1"),
      Map.of("a", "1", "b", "2"),
      Map.of("a", "1", "b", "2", "c", "3"),
      Map.of("a", "1", "b", "2", "c", "3", "d", "4"),
      Map.of("a", "1", "b", "2", "c", "3", "d", "4", "e", "5"),
      Map.of("a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6"),
      Map.of("a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6", "g", "7"),
      Map.of("a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6", "g", "7", "h", "8"),
      Map.of(
          "a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6", "g", "7", "h", "8", "i", "9"),
      Map.of(
          "a", "1", "b", "2", "c", "3", "d", "4", "e", "5", "f", "6", "g", "7", "h", "8", "i", "9",
          "j", "10"),
      Map.ofEntries(Map.entry("a", "1"), Map.entry("b", "2")),
      Optional.empty(),
      Optional.of("a")
    };
    registry.elementKind(new ElementKind(new Name("collections_" + built.length)));
  }
}
