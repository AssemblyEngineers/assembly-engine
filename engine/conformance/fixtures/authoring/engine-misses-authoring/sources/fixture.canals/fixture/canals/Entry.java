package fixture.canals;

import fixture.canals.authoring.Lock;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names `Lock`, which only the authoring part of this jar holds, with a class literal. The class
/// literal throws when it runs, before the kind is registered. The class is compiled from a stub.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object lock = Lock.class;
    registry.elementKind(new ElementKind(new Name("canals")));
  }
}
