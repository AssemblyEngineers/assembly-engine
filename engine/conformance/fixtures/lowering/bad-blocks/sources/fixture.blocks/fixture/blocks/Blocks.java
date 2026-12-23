package fixture.blocks;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// A component whose lowerers give one part each, through the form a `way` member picks, of the
/// block a `fault` member picks. Every block but that of fault 0 is one a plan cannot hold.
public final class Blocks implements Component {
  private static final Name AT = new Name("at");
  private static final Name WAY = new Name("way");
  private static final Name FAULT = new Name("fault");
  private static final Name LINE = new Name("line");
  private static final Name POSTS = new Name("posts");

  // 257 characters, one more than a resource location holds.
  private static final String LONG_ID =
      "minecraft:abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefghi/abcdefg";

  private Role body;

  @Override
  public void register(Registry registry) {
    body = registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));

    Member fault = new Member(FAULT, Member.Type.INTEGER);
    registry.elementKind(
        new ElementKind(
            new Name("probe"),
            List.of(new Member(AT, Member.Type.BOX), new Member(WAY, Member.Type.INTEGER), fault),
            List.of(),
            List.of(),
            new Probe(this)));
    registry.partKind(new PartKind(new Name("peg"), List.of(fault), new Peg(this)));
  }

  private Part part(long fault) {
    return Part.of(body, "probe", state((int) fault));
  }

  private static BlockState state(int fault) {
    switch (fault) {
      case 1:
        return new BlockState("minecraft:stone[bad]", Map.of());
      case 2:
        return new BlockState(LONG_ID, Map.of());
      case 3:
        return new BlockState("minecraft:stone", Map.of("Bad Name", "x"));
      case 4:
        return new BlockState("minecraft:stone", Map.of("half", "TOP"));
      default:
        return new BlockState("minecraft:stone", Map.of());
    }
  }

  private Form form(int way, Box box, long fault) {
    Part part = part(fault);
    Position from = box.min();
    Position to = new Position(from.x() + 1, from.y(), from.z());
    List<Anchor> path = List.of(new Anchor.At(from), new Anchor.At(to));
    switch (way) {
      case 0:
        return new Form.Solid(box, part);
      case 1:
        return new Form.Cells(Map.of(from, part));
      case 2:
        return new Form.Stamp(new Anchor.At(from), 0, Map.of(new Position(0, 0, 0), part));
      case 3:
        return new Form.Sweep(path, List.of(new Section(0, 0, part)));
      case 4:
        return new Form.Sweep(
            path,
            List.of(Long.valueOf(0), Long.valueOf(0)),
            Path.Laying.SEGMENTED,
            List.of(),
            List.of(),
            List.of(new Key(new Place.Station(0), List.of(new Section(0, 0, part)))),
            List.of());
      case 5:
        return braced(path, new Brace.Parts(part), Optional.empty());
      case 6:
        return braced(path, new Brace.Parts(part(0)), Optional.of(new Brace.Parts(part)));
      case 7:
        return new Form.Columns(box, part, List.of());
      case 8:
        return new Form.GuardedSolid(box, part, List.of("minecraft:air"));
      default:
        return new Form.Sweep(
            path, List.of(new Section(0, 0, part)), List.of(new Slot(POSTS, 0, 1, 1)));
    }
  }

  /// A sweep of one section of stone with a brace that climbs from it.
  private Form braced(List<Anchor> path, Brace.Parts parts, Optional<Brace.Parts> joints) {
    Brace brace = new Brace(new Brace.End(LINE), new Brace.End(LINE, 0, 2), 1, 1, 0, parts, joints);
    return new Form.Sweep(
        path,
        List.of(Long.valueOf(0), Long.valueOf(0)),
        Path.Laying.SEGMENTED,
        List.of(new Section(0, 0, 0, part(0), Optional.of(LINE))),
        List.of(),
        List.of(),
        List.of(brace));
  }

  private static final class Probe implements Lowerer {
    private final Blocks blocks;

    Probe(Blocks blocks) {
      this.blocks = blocks;
    }

    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      return List.of(
          blocks.form((int) element.integer(WAY), element.box(AT), element.integer(FAULT)));
    }
  }

  private static final class Peg implements PartLowerer {
    private final Blocks blocks;

    Peg(Blocks blocks) {
      this.blocks = blocks;
    }

    @Override
    public Map<Position, Part> lower(Element element) throws LoweringRefusal {
      return Map.of(new Position(0, 0, 0), blocks.part(element.integer(FAULT)));
    }
  }
}
