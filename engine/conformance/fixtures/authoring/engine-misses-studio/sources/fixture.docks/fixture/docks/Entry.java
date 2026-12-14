package fixture.docks;

import fixture.docks.studio.Pane;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names `Pane`, which only the studio part of this jar holds, with a class literal. The class
/// literal throws when it runs, before the kind is registered. The class is compiled from a stub.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object pane = Pane.class;
    registry.elementKind(new ElementKind(new Name("docks")));
  }
}
