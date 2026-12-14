package fixture.elements;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A component built against level 0.5.7, which declares a list of element names and an optional
/// element, and whose lowerers read through them. A junction reads the facet and the feature of
/// each road its list names, by index, and of the road its optional member names when it holds one.
/// Eight kinds read through an optional element member that the design leaves out, each going about
/// the failure its own way, and a follower reads the facet of any element.
public final class Entry implements Component {
  private static final Name ARMS = new Name("arms");
  private static final Name SPUR = new Name("spur");
  private static final Name VIA = new Name("via");
  private static final Name FROM = new Name("from");
  private static final Name SIZE = new Name("size");
  private static final RoleName FRAME_READ = new RoleName("elements:frame");
  private static final List<String> READERS =
      List.of(
          "plain", "catching", "refusing", "nulling", "checked", "erroring", "foreign", "checking");

  @Override
  public void register(Registry registry) {
    Role frame =
        registry.role(new RoleDeclaration(new Name("frame"), SpatialClass.BODY, Scope.UNSCOPED));

    registry.elementKind(
        new ElementKind(
            new Name("road"),
            List.of(),
            List.of(Member.required(SIZE, Member.Type.INTEGER)),
            List.of(),
            new Road(frame)));
    registry.elementKind(
        new ElementKind(
            new Name("junction"),
            List.of(Member.elements(ARMS), Member.optional(SPUR, Member.Type.ELEMENT)),
            List.of(),
            List.of(
                new Read.OfFacet(ARMS, FRAME_READ),
                new Read.OfFeature(ARMS, SIZE),
                new Read.OfFacet(SPUR, FRAME_READ)),
            new Junction(frame)));
    registry.elementKind(
        new ElementKind(
            new Name("follower"),
            List.of(Member.required(FROM, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfFacet(FROM, FRAME_READ)),
            new Reader("follower", frame)));
    for (int index = 0; index < READERS.size(); index++) {
      String reader = READERS.get(index);
      registry.elementKind(
          new ElementKind(
              new Name(reader),
              List.of(Member.optional(VIA, Member.Type.ELEMENT)),
              List.of(),
              List.of(new Read.OfFacet(VIA, FRAME_READ)),
              new Reader(reader, frame)));
    }
  }

  private static Form cell(Role role, long x) {
    return new Form.Solid(
        new Box(new Position(x, 0, 0), new Position(x, 0, 0)),
        Part.of(role, "p", new BlockState("minecraft:stone", Map.of())));
  }

  private static void expect(boolean held) {
    if (!held) {
      throw new IllegalStateException("a read went wrong");
    }
  }

  /// Sets one cell and publishes a size.
  private static final class Road implements Lowerer {
    private final Role frame;

    Road(Role frame) {
      this.frame = frame;
    }

    @Override
    public List<Form> lower(Element element) {
      return List.of(cell(frame, 0), new Form.Feature(SIZE, new Value.OfInteger(3)));
    }
  }

  /// Reads each road of its list by index, and the road of its optional member when it holds one.
  private static final class Junction implements Lowerer {
    private final Role frame;

    Junction(Role frame) {
      this.frame = frame;
    }

    @Override
    public List<Form> lower(Element element) {
      int count = element.count(ARMS);
      expect(count == (element.name().text().equals("lone") ? 0 : 2));
      for (int index = 0; index < count; index++) {
        expect(element.facet(ARMS, index, FRAME_READ).sets(new Position(0, 0, 0)));
        expect(((Value.OfInteger) element.feature(ARMS, index, SIZE)).integer() == 3);
        expect(element.element(ARMS, index).text().length() > 0);
      }
      expect(refusesPast(element, count));
      expect(refusesWithoutIndex(element));

      // Only the hub names a spur, and a name in the list may be repeated.
      expect(element.has(SPUR) == element.name().text().equals("hub"));
      if (element.has(SPUR)) {
        expect(element.facet(SPUR, FRAME_READ).sets(new Position(0, 0, 0)));
      }
      return List.of(cell(frame, 1));
    }

    // An index past the list is an argument error.
    private static boolean refusesPast(Element element, int count) {
      try {
        element.facet(ARMS, count, FRAME_READ);
      } catch (IllegalArgumentException past) {
        return true;
      }
      return false;
    }

    // So is a call without an index for a member that is a list.
    private static boolean refusesWithoutIndex(Element element) {
      try {
        element.facet(ARMS, FRAME_READ);
      } catch (IllegalArgumentException list) {
        return true;
      }
      return false;
    }
  }

  /// Reads the facet of the element its member names, and goes about the failure of a member the
  /// design left out as its mode says.
  private static final class Reader implements Lowerer {
    private final String mode;
    private final Role frame;

    Reader(String mode, Role frame) {
      this.mode = mode;
      this.frame = frame;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      if (mode.equals("checking")) {
        if (element.has(VIA)) {
          element.facet(VIA, FRAME_READ);
        }
        return List.of(cell(frame, 3));
      }
      if (mode.equals("follower")) {
        element.facet(FROM, FRAME_READ);
        return List.of(cell(frame, 2));
      }
      if (mode.equals("plain")) {
        element.facet(VIA, FRAME_READ);
        return List.of(cell(frame, 2));
      }

      boolean failed = false;
      try {
        element.facet(VIA, FRAME_READ);
      } catch (IllegalStateException absent) {
        failed = true;
      }
      expect(failed);
      return end();
    }

    // What the lowerer does once it has caught the failure.
    private List<Form> end() throws LoweringRefusal {
      if (mode.equals("refusing")) {
        throw new LoweringRefusal("no element to read");
      }
      if (mode.equals("nulling")) {
        return null;
      }
      if (mode.equals("checked")) {
        Entry.<RuntimeException>sneak(new Exception("thrown after the failure"));
      }
      if (mode.equals("erroring")) {
        throw new AssertionError("an error after the failure");
      }
      if (mode.equals("foreign")) {
        Role other = new Role(new RoleName("elements:other"), SpatialClass.BODY, Scope.UNSCOPED);
        return List.of(cell(other, 2));
      }
      return List.of(cell(frame, 2));
    }
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> void sneak(Throwable thrown) throws E {
    throw (E) thrown;
  }
}
