package fixture.bell;

import java.util.List;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// One usable alternative cannot excuse an invalid declaration in the same field.
public final class Needs implements Component {
  @Override
  public void register(Registry registry) {
    var own = new Aspect.Id("sample.bell", new Name("bright"));
    var missing = new Aspect.Id("sample.echo", new Name("missing"));
    var indirect = new Aspect.Id("sample.music", new Name("tunable"));
    var voices = Member.elements(new Name("voices")).needing(own, missing);
    var source = new Member(new Name("source"), Member.Type.ELEMENT).needing(indirect, own);
    var notes = Member.records(new Name("notes"), source);
    registry.elementKind(ElementKind.dataOnly(new Name("song"), List.of(voices, notes)));
    registry.aspect(new Aspect(own, List.of(new Aspect.Need(voices.name(), voices.type()))));
  }
}
