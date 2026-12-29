package fixture.toolpeers;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// A drawing component with a line whose reference is purely descriptive.
public final class EnginePart implements Component, Lowerer {
  private static final Member PATH = new Member(new Name("path"), Member.Type.POSITIONS);
  private static final Member RISE = Member.optional(new Name("rise"), Member.Type.INTEGER);

  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("style"),
            List.of(RISE, Member.optional(new Name("gap"), Member.Type.INTEGER)),
            new MemberPresentation.Kind(
                List.of(declared(RISE, MemberPresentation.builder().defaultValue(1))), List.of())));
    registry.elementKind(
        new ElementKind(new Name("stroke"), List.of(PATH), List.of(), List.of(), this),
        new PeerPlace(List.of(PATH.name()), 2, 3, 1, List.of(), List.of(), List.of()));
    registry.elementKind(
        new ElementKind(new Name("open"), List.of(PATH), List.of(), List.of(), this));
    registry.elementKind(new ElementKind(new Name("blank")));
    registry.elementKind(
        line(),
        new PeerPlace(
            List.of(PATH.name()), 1, 0, 2, List.of(), List.of(), List.of(new Name("reference"))));
  }

  private ElementKind line() {
    var width = Member.optional(new Name("width"), Member.Type.INTEGER);
    var weight = Member.optional(new Name("weight"), Member.Type.INTEGER);
    var reference = Member.optional(new Name("reference"), Member.Type.ELEMENT);
    var file = Member.optional(new Name("file"), Member.Type.DATA_FILE);
    var kit = Member.optional(Member.kitFile(new Name("kit")));
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                declared(weight, MemberPresentation.builder().defaultValue(2)),
                declared(RISE, MemberPresentation.builder().inherits(RISE.name())),
                declared(
                    kit,
                    MemberPresentation.builder().defaultDataFile("fixture.halls:plain.aekit"))),
            List.of());
    return new ElementKind(
        new Name("line"),
        List.of(PATH, width, weight, RISE, reference, file, kit),
        List.of(),
        List.of(new Read.OfDigest(reference.name())),
        this,
        presentation);
  }

  private static MemberPresentation.Declaration declared(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  @Override
  public List<Form> lower(Element element) {
    return List.of();
  }
}
