package fixture.others.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// A second component with a kind `pier` of its own, a kind `tower` and settings of the group name
/// that the first component also declares, so that a site using both cannot read either group
/// except through an element of its component. A `gate` can name an element of another component,
/// and `tag` is a name that `fixture.named` gives a kind too, there with a `fits` that names none.
public final class Entry implements Component {
  private static final Member AT = new Member(new Name("at"), Member.Type.BOX);

  @Override
  public void register(Registry registry) {
    var setting = Member.optional(new Name("rise"), Member.Type.INTEGER);
    registry.settings(
        new SettingsDeclaration(
            new Name("style"),
            List.of(setting),
            new MemberPresentation.Kind(
                List.of(declared(setting, MemberPresentation.builder().defaultValue(2).build())),
                List.of())));

    var height = Member.optional(new Name("height"), Member.Type.INTEGER);
    var rise = Member.optional(new Name("rise"), Member.Type.INTEGER);
    registry.elementKind(
        ElementKind.dataOnly(new Name("pier"), List.of(AT, height, rise))
            .withPresentation(
                new MemberPresentation.Kind(
                    List.of(
                        declared(height, MemberPresentation.builder().defaultValue(9).build()),
                        declared(
                            rise, MemberPresentation.builder().inherits(new Name("rise")).build())),
                    List.of())));
    registry.elementKind(ElementKind.dataOnly(new Name("tower"), List.of(AT)));
    var fits = Member.optional(new Name("fits"), Member.Type.ELEMENT);
    registry.elementKind(ElementKind.dataOnly(new Name("gate"), List.of(AT, fits)));
    registry.elementKind(ElementKind.dataOnly(new Name("tag"), List.of(AT, fits)));
  }

  private static MemberPresentation.Declaration declared(Member member, MemberPresentation facts) {
    return new MemberPresentation.Declaration(member, facts, List.of());
  }
}
