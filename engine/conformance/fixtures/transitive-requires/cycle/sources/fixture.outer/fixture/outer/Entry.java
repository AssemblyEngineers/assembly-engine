package fixture.outer;

import fixture.south.api.Lane;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.south`, which this does not require. It reaches `fixture.south`
/// because `fixture.north`, which it requires, requires `fixture.south`. The class is compiled from
/// a stub that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("outer_" + Lane.word())));
  }
}
