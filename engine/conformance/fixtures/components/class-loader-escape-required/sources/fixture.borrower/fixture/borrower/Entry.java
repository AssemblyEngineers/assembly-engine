package fixture.borrower;

import fixture.lender.api.Loaders;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Object proxyLoader = Loaders.loaderOf(registry.getClass());
    Object engine = Loaders.loaderOf(proxyLoader.getClass());
    Object where =
        Loaders.resource(engine, "org/assemblyengine/engine/registry/ComponentRegistry.class");
    registry.elementKind(new ElementKind(new Name(where == null ? "hidden" : "found")));
  }
}
