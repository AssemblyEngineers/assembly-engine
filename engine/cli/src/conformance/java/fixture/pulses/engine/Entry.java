package fixture.pulses.engine;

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
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A pulse sets one block on the floor, then reports its own spacing problem.
public final class Entry implements Component, Lowerer, Rule {
  @Override
  public void register(Registry registry) {
    var pulse = new Name("pulse");
    registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            pulse,
            List.of(new Member(new Name("rate"), Member.Type.INTEGER)),
            List.of(),
            List.of(),
            this));
    registry.rule(new RuleDeclaration(pulse, new Name("spacing"), 1, this));
  }

  @Override
  public List<Form> lower(Element element) {
    var at = new Position(2, 0, 6);
    var role = new Role(new RoleName("pulses:body"), SpatialClass.BODY, Scope.UNSCOPED);
    var block = new BlockState("minecraft:stone", Map.of());
    return List.of(new Form.Solid(new Box(at, at), Part.of(role, "pulse", block)));
  }

  @Override
  public List<String> check(Element element, WorldView view) {
    return List.of("Leave one empty cell between pulses.");
  }
}
