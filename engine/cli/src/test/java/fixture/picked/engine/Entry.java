package fixture.picked.engine;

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
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// Registers a road with every way a member gets a value: written, the kind's default, a setting of
/// the component, a data file and a default data file.
public final class Entry implements Component {
  private static final Member PATH = new Member(new Name("path"), Member.Type.POSITIONS);
  private static final Member WIDTH = Member.optional(new Name("width"), Member.Type.INTEGER);
  private static final Member LANES = Member.optional(new Name("lanes"), Member.Type.INTEGER);
  private static final Member SURFACE = Member.optional(new Name("surface"), Member.Type.DATA_FILE);
  private static final Member EDGE = Member.optional(new Name("edge"), Member.Type.DATA_FILE);
  private static final Member NEXT = Member.optional(new Name("next"), Member.Type.ELEMENT);
  private static final Member STYLE = Member.optional(Member.kitFile(new Name("style")));

  @Override
  public void register(Registry registry) {
    registry.settings(
        new SettingsDeclaration(
            new Name("picked_settings"),
            List.of(LANES),
            new MemberPresentation.Kind(
                List.of(presented(LANES, MemberPresentation.builder().defaultValue(2))),
                List.of())));
    registry.elementKind(
        new ElementKind(
            new Name("road"),
            List.of(PATH, WIDTH, LANES, SURFACE, EDGE, NEXT, STYLE),
            List.of(),
            List.of(new Read.OfDigest(NEXT.name())),
            new Closing(),
            new MemberPresentation.Kind(
                List.of(
                    presented(WIDTH, MemberPresentation.builder().defaultValue(7)),
                    presented(LANES, MemberPresentation.builder().inherits(new Name("lanes"))),
                    presented(
                        EDGE,
                        MemberPresentation.builder().defaultDataFile("fixture.halls:edge.txt"))),
                List.of())));
  }

  private static MemberPresentation.Declaration presented(
      Member member, MemberPresentation.Builder facts) {
    return new MemberPresentation.Declaration(member, facts.build(), List.of());
  }

  /// Sets no cell, and refuses one width, so that a site can hold a road that does not lower.
  public static final class Closing implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (element.has(new Name("width")) && element.integer(new Name("width")) == 999) {
        throw new LoweringRefusal("closed");
      }
      return List.of();
    }
  }
}
