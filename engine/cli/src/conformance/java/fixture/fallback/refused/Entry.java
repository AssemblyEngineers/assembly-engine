package fixture.fallback.refused;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Registers three kinds, each with a default that no member can have: one on a required member,
/// one that names no library and one on a solved data file.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        kind(
            "required",
            new Member(new Name("style"), Member.Type.ELEMENT),
            MemberPresentation.builder().defaultElement(new Name("plain_style")).build()));
    registry.elementKind(
        kind(
            "unqualified",
            Member.optional(new Name("notes"), Member.Type.DATA_FILE),
            MemberPresentation.builder().defaultDataFile("notes/plain.txt").build()));
    registry.elementKind(
        kind(
            "solved",
            Member.solvedDataFile(new Name("answer")),
            MemberPresentation.builder()
                .defaultDataFile("fixture.fallback:notes/plain.txt")
                .build()));
  }

  private static ElementKind kind(String name, Member member, MemberPresentation facts) {
    var presentation =
        new MemberPresentation.Kind(
            List.of(new MemberPresentation.Declaration(member, facts, List.of())), List.of());
    return ElementKind.dataOnly(new Name(name), List.of(member)).withPresentation(presentation);
  }
}
