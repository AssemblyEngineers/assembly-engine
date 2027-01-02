package fixture.tiles;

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
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// A component with a registered take-out whose ordinary placement covers a box.
public final class Entry implements Component, Lowerer {
  private static final Name BOX = new Name("box");
  private static final Name REMOVE = new Name("remove");
  private Role tile;

  @Override
  public void register(Registry registry) {
    tile = registry.role(new RoleDeclaration(new Name("tile"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("tiles"),
            List.of(new Member(BOX, Member.Type.BOX), Member.choice(REMOVE, "no", "yes")),
            List.of(),
            List.of(),
            this));
    registry.takeOut(new TakeOutDeclaration(REMOVE, "yes", List.of(tile)));
  }

  @Override
  public List<Form> lower(Element element) {
    if (element.choice(REMOVE) == 1) return List.of();
    var stone = new BlockState("minecraft:stone", Map.of());
    return List.of(new Form.Solid(element.box(BOX), Part.of(tile, "tile", stone)));
  }
}
