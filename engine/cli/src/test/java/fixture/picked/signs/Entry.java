package fixture.picked.signs;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// A second component, whose kind a tool of another one picks.
public final class Entry implements Component {
  private static final Member HEIGHT = Member.optional(new Name("height"), Member.Type.INTEGER);
  private static final Member SIZE = Member.optional(new Name("size"), Member.Type.INTEGER);
  private static final Member SCALE = Member.optional(new Name("scale"), Member.Type.INTEGER);

  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("sign_settings"),
            List.of(SCALE),
            new MemberPresentation.Kind(
                List.of(presented(SCALE, MemberPresentation.builder().defaultValue(4))),
                List.of())));
    registry.elementKind(
        new ElementKind(
            new Name("sign"),
            List.of(HEIGHT, SIZE),
            List.of(),
            List.of(),
            new Empty(),
            new MemberPresentation.Kind(
                List.of(
                    presented(HEIGHT, MemberPresentation.builder().defaultValue(3)),
                    presented(SIZE, MemberPresentation.builder().inherits(new Name("scale")))),
                List.of())));
  }

  private static MemberPresentation.Declaration presented(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  /// Sets no cell.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
