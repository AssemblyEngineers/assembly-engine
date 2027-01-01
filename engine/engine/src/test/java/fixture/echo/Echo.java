package fixture.echo;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The same local word has a different definition, registered after its claimant.
public final class Echo implements Component {
  @Override
  public void register(Registry registry) {
    var id = new Aspect.Id("sample.echo", new Name("tunable"));
    var delay = new Name("delay");
    var echo = ElementKind.dataOnly(new Name("echo"), List.of(Member.integers(delay)));
    registry.elementKind(echo.withAspects(id));
    registry.aspect(new Aspect(id, List.of(new Aspect.Need(delay, Member.Type.INTEGERS))));
    registry.aspect(
        new Aspect(
            new Aspect.Id("sample.echo", new Name("adjustable")),
            List.of(new Aspect.Need(delay, Member.Type.INTEGERS))));
  }
}
