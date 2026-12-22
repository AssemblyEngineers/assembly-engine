package fixture.names;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// A component with one data-only kind whose guides define names that its braces refer to.
public final class Names implements Component {
  @Override
  public void register(Registry registry) {
    Name guide = new Name("guide");
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("frame"),
            List.of(
                Member.records(
                    new Name("guides"),
                    Member.definesName(new Name("name"), guide),
                    new Member(new Name("rise"), Member.Type.INTEGER)),
                Member.optional(
                    Member.records(
                        new Name("braces"),
                        Member.refersToName(new Name("from"), guide),
                        Member.refersToName(new Name("to"), guide))))));
  }
}
