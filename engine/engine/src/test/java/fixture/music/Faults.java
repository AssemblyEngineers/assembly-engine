package fixture.music;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Bad definitions belong to the defining component even when no kind claims them.
public final class Faults implements Component {
  @Override
  public void register(Registry registry) {
    var pitch = new Aspect.Need(new Name("pitch"), Member.Type.INTEGER);
    var id = new Aspect.Id("sample.music", new Name("pitched"));
    registry.aspect(new Aspect(id, List.of(pitch)));
    registry.aspect(new Aspect(id, List.of(pitch)));
    registry.aspect(new Aspect(new Aspect.Id("sample.music", new Name("empty")), List.of()));
    var repeated = new Aspect.Id("sample.music", new Name("repeated"));
    registry.aspect(new Aspect(repeated, List.of(pitch, pitch, pitch)));
    registry.elementKind(ElementKind.dataOnly(new Name("flute"), List.of()).withAspects(repeated));
    registry.aspect(new Aspect(new Aspect.Id("sample.echo", new Name("stolen")), List.of(pitch)));
  }
}
