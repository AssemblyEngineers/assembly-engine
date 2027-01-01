package fixture.music.engine;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The tool's owner has two definitions and a kind with the right member but no claim.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    var pitch = new Name("pitch");
    var needs = List.of(new Aspect.Need(pitch, Member.Type.INTEGER));
    for (String word : List.of("tunable", "silent")) {
      registry.aspect(new Aspect(new Aspect.Id("fixture.music", new Name(word)), needs));
    }
    registry.elementKind(
        ElementKind.dataOnly(new Name("drum"), List.of(new Member(pitch, Member.Type.INTEGER))));
  }
}
