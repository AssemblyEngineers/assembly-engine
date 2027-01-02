package fixture.presence.engine;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The same solver sees a checked reference to a kind with a declared claim.
public final class Needs implements Component {
  @Override
  public void register(Registry registry) {
    var id = new Aspect.Id("fixture.presence", new Name("audible"));
    var source = Member.optional(new Name("source"), Member.Type.ELEMENT).needing(id);
    Entry.register(
        registry, source, Member.optional(Member.openName(new Name("style"), new Name("tune"))));
    var pitch = new Member(new Name("pitch"), Member.Type.INTEGER);
    var tone = ElementKind.dataOnly(new Name("tone"), List.of(pitch));
    registry.elementKind(tone.withAspects(id));
    registry.aspect(new Aspect(id, List.of(new Aspect.Need(pitch.name(), pitch.type()))));
  }
}
