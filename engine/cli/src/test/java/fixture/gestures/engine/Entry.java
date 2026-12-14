package fixture.gestures.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers small spatial and selection targets for real worker gesture tests.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(
                Member.optional(new Member(new Name("shape"), Member.Type.POSITIONS)),
                new Member(new Name("height"), Member.Type.INTEGER)),
            List.of(),
            List.of(),
            new Empty()));
    registry.elementKind(new ElementKind(new Name("other")));
  }

  /// Keeps test declarations independent of a world snapshot.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
