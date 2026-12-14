package fixture.placement.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers the fixture's position member without requiring a world snapshot.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    var shape = Member.optional(new Member(new Name("shape"), Member.Type.POSITIONS));
    registry.elementKind(
        new ElementKind(new Name("route"), List.of(shape), List.of(), List.of(), new Empty()));
  }

  /// Produces no world forms for a route used only as a placement target.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
