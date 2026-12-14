package fixture.conditions_declared;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.space.Side;
import java.util.List;

public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name beam = new Name("beam");
    Role frame =
        registry.role(new RoleDeclaration(new Name("frame"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(new ElementKind(beam));
    registry.seamCondition(
        new SeamCondition(beam, List.of(new Name("arch")), List.of("minecraft:stone")));
    registry.seamCondition(new SeamCondition(beam, List.of(), List.of("minecraft:dirt")));
    registry.supportCondition(
        new SupportCondition(
            beam,
            frame,
            Side.DOWN,
            List.of("minecraft:stone"),
            SupportCondition.SturdyFace.DOES_NOT_MEET));
    registry.supportCondition(
        new SupportCondition(
            beam, frame, Side.NORTH, List.of(), SupportCondition.SturdyFace.MEETS));
  }
}
