package fixture.brass;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// A claimant whose kind name also exists in a different assembly.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    var id = new Aspect.Id("fixture.music", new Name("tunable"));
    var pitch = new Member(new Name("pitch"), Member.Type.INTEGER);
    registry.elementKind(ElementKind.dataOnly(new Name("bell"), List.of(pitch)).withAspects(id));
  }
}
