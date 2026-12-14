package fixture.badread;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// A component built against level 0.5.8, which registers a read of a digest through a member of
/// type `INTEGER`, which names no element.
public final class Entry implements Component {
  private static final Name WIDTH = new Name("width");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(new Member(WIDTH, Member.Type.INTEGER)),
            List.of(),
            List.of(new Read.OfDigest(WIDTH)),
            new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
