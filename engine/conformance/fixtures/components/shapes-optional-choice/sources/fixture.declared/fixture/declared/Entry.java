package fixture.declared;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// A component built against level 0.5.3, which declares an optional data file, a choice, an
/// optional integer and an optional choice, and whose lowerer tests `has` before it reads and reads
/// `choice` as the index of a word.
public final class Entry implements Component {
  private static final Name SOLVED = new Name("solved");
  private static final Name MODE = new Name("mode");
  private static final Name SPEED = new Name("speed");
  private static final Name SURFACE = new Name("surface_kind");

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            Member.optional(SOLVED, Member.Type.DATA_FILE),
            Member.choice(MODE, "surface", "tunnel", "viaduct"),
            Member.optional(SPEED, Member.Type.INTEGER),
            Member.optional(Member.choice(SURFACE, "asphalt", "gravel")));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      if (element.name().text().equals("alpha")) {
        expect(!element.has(SOLVED) && !element.has(SPEED) && !element.has(SURFACE));
        expect(element.choice(MODE) == 1);
        expect(refuses(element));
      } else {
        expect(element.has(SPEED) && element.integer(SPEED) == 80);
        expect(element.has(SURFACE) && element.choice(SURFACE) == 1);
        expect(element.choice(MODE) == 2);
      }
      return List.of();
    }

    private static boolean refuses(Element element) {
      try {
        element.integer(SPEED);
      } catch (IllegalStateException absent) {
        return true;
      }
      return false;
    }

    private static void expect(boolean held) {
      if (!held) {
        throw new IllegalStateException("a member read wrong");
      }
    }
  }
}
