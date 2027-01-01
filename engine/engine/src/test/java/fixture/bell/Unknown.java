package fixture.bell;

import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// A transitive export, an unrecognized ID and an owner without definitions.
public final class Unknown implements Component {
  @Override
  public void register(Registry registry) {
    var bell = new ElementKind(new Name("bell"));
    registry.elementKind(
        bell.withAspects(
            new Aspect.Id("sample.silent", new Name("tunable")),
            new Aspect.Id("sample.music", new Name("tunable")),
            new Aspect.Id("sample.echo", new Name("missing"))));
  }
}
