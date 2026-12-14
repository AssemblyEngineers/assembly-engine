package fixture.legacyread;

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

/// A component built against level 0.5.0, which registers a kind that reads a feature of the
/// element its `on` member names, with the constructors and records that level has.
public final class Entry implements Component {
  private static final Name ON = new Name("on");
  private static final Name LEVEL = new Name("level");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("base"),
            List.of(new Member(new Name("height"), Member.Type.INTEGER)),
            List.of(new Member(LEVEL, Member.Type.INTEGER)),
            List.of(),
            new Forms()));
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(new Member(ON, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfFeature(ON, LEVEL)),
            new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
