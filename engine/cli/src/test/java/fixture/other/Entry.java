package fixture.other;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The same local aspect word, with a different owner and a colliding kind name.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    var id = new Aspect.Id("fixture.other", new Name("tunable"));
    var pitch = new Name("pitch");
    registry.aspect(new Aspect(id, List.of(new Aspect.Need(pitch, Member.Type.INTEGER))));
    registry.elementKind(
        ElementKind.dataOnly(new Name("bell"), List.of(new Member(pitch, Member.Type.INTEGER)))
            .withAspects(id));
  }
}
