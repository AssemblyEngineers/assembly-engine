package fixture.merges;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import java.util.List;
import java.util.Map;

/// The component of the merge cases. Its one kind, `lap`, is a solid of one block over its `at` box
/// under an overlay role, so the cases can set the properties that two elements' overlays merge.
/// Its roles and its kind are those of `base/kinds.txt` and `base/roles.txt`, and what the lowerer
/// gives is what the cases' `lowered.txt` lists. The jar also holds a `families.json`, which
/// declares the merge of the fence, the grass block and the stairs, and no more is said of it here.
public final class Merges implements Component {
  @Override
  public void register(Registry registry) {
    Role overlay =
        registry.role(
            new RoleDeclaration(new Name("overlay"), SpatialClass.OVERLAY, Scope.UNSCOPED));
    Role glaze =
        registry.role(new RoleDeclaration(new Name("glaze"), SpatialClass.OVERLAY, Scope.SCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("lap"),
            List.of(
                new Member(Lap.AT, Member.Type.BOX),
                new Member(Lap.BLOCK, Member.Type.RESOURCE_ID),
                new Member(Lap.ROLE, Member.Type.INTEGER),
                new Member(Lap.SETS, Member.Type.INTEGER)),
            List.of(),
            List.of(),
            new Lap(overlay, glaze)));
  }

  /// The lowerer of `lap`: one solid of the block, tagged `lap`, under `merges:overlay` for `role`
  /// 0 and `merges:glaze`, an overlay under a scoped role, for 1. The bits of `sets` give the
  /// block's state: 1 sets `north` to `true`, 2 `east`, 4 `south`, 8 `west`, 16 `waterlogged`,
  /// 32 `snowy`, 64 `facing` to `south` and 128 `half` to `top`, and a property whose bit is clear
  /// is left to the block's default.
  private static final class Lap implements Lowerer {
    static final Name AT = new Name("at");
    static final Name BLOCK = new Name("block");
    static final Name ROLE = new Name("role");
    static final Name SETS = new Name("sets");

    private static final String[] NAMES = {
      "north", "east", "south", "west", "waterlogged", "snowy", "facing", "half"
    };
    private static final String[] VALUES = {
      "true", "true", "true", "true", "true", "true", "south", "top"
    };

    private final Role overlay;
    private final Role glaze;

    Lap(Role overlay, Role glaze) {
      this.overlay = overlay;
      this.glaze = glaze;
    }

    // The classes a component may name give `Map.entry` and `Map.ofEntries` and no map that is
    // built by putting, so the entries are counted and then put in an array.
    @Override
    @SuppressWarnings("unchecked")
    public List<Form> lower(Element element) {
      long sets = element.integer(SETS);
      int count = 0;
      for (int bit = 0; bit < NAMES.length; bit++) {
        if ((sets & (1L << bit)) != 0) {
          count++;
        }
      }
      Map.Entry<String, String>[] entries = (Map.Entry<String, String>[]) new Map.Entry[count];
      int next = 0;
      for (int bit = 0; bit < NAMES.length; bit++) {
        if ((sets & (1L << bit)) != 0) {
          entries[next] = Map.entry(NAMES[bit], VALUES[bit]);
          next++;
        }
      }
      Role role = element.integer(ROLE) == 0 ? overlay : glaze;
      BlockState content = new BlockState(element.resourceId(BLOCK), Map.ofEntries(entries));
      return List.of(new Form.Solid(element.box(AT), Part.of(role, "lap", content)));
    }
  }
}
