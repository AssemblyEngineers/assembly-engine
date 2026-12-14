package fixture.legacy;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// A component built against level 0.5.0, which declares its members with the two-part constructor
/// and reads them as that level does. Its members are required.
public final class Entry implements Component {
  private static final Name CLASS = new Name("class");
  private static final Name SPEED = new Name("speed");

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            new Member(CLASS, Member.Type.RESOURCE_ID), new Member(SPEED, Member.Type.INTEGER));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      if (!element.resourceId(CLASS).equals("transport:freeway_13") || element.integer(SPEED) != 80) {
        throw new IllegalStateException("a required member read wrong");
      }
      return List.of();
    }
  }
}
