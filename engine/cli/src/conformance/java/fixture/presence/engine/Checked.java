package fixture.presence.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// The same solver and lowerer, with stricter declarations for both names.
public final class Checked implements Component {
  @Override
  public void register(Registry registry) {
    Entry.register(
        registry,
        Member.optional(new Name("source"), Member.Type.ELEMENT).requiringElement(),
        Member.optional(
            Member.openName(new Name("style"), new Name("tune")).warningOnUnmatchedName()));
    var kit = Member.optional(Member.kitFile(new Name("kit")));
    var fallback =
        MemberPresentation.builder().defaultDataFile("fixture.colors:default.aekit").build();
    registry.elementKind(
        ElementKind.dataOnly(new Name("palette"), List.of(kit))
            .withPresentation(
                new MemberPresentation.Kind(List.of(kit.withPresentation(fallback)), List.of())));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("sample"),
            List.of(
                open("color", "role"),
                open("line", "brace"),
                open("panel", "section"),
                open("dot", "part"),
                Member.optional(Member.definesName(new Name("alias"), new Name("role"))))));
  }

  private static Member open(String name, String scope) {
    return Member.optional(
        Member.openName(new Name(name), new Name(scope)).warningOnUnmatchedName());
  }
}
