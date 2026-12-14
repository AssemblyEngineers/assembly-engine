package fixture.conditions;

import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SeamCondition;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.SupportCondition;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.space.Side;
import java.util.List;

/// The component of the extension condition fixtures. A `lane` is a sweep of logs that must end at
/// a `port`, or at bedrock; a `strip` is the same sweep with no condition; a `port` is a stone; a
/// `lamp` is logs that must stand on bedrock; a `hook` is logs that must lean on a sturdy face to
/// the north; and a `rim` is logs that must lean on bedrock or a sturdy face to the east.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role track = role(registry, "track");
    Role port = role(registry, "port");
    Role lamp = role(registry, "lamp");
    Role hook = role(registry, "hook");
    Role rim = role(registry, "rim");
    Member from = new Member(Kind.FROM, Member.Type.BOX);
    Member to = new Member(Kind.TO, Member.Type.BOX);
    Member at = new Member(Kind.AT, Member.Type.BOX);

    kind(registry, "lane", List.of(from, to), new Kind(true, track, "minecraft:oak_log"));
    kind(registry, "strip", List.of(from, to), new Kind(true, track, "minecraft:oak_log"));
    kind(registry, "port", List.of(at), new Kind(false, port, "minecraft:stone"));
    kind(registry, "lamp", List.of(at), new Kind(false, lamp, "minecraft:oak_log"));
    kind(registry, "hook", List.of(at), new Kind(false, hook, "minecraft:oak_log"));
    kind(registry, "rim", List.of(at), new Kind(false, rim, "minecraft:oak_log"));

    registry.seamCondition(
        new SeamCondition(
            new Name("lane"), List.of(new Name("port")), List.of("minecraft:bedrock")));
    registry.supportCondition(
        new SupportCondition(
            new Name("lamp"),
            lamp,
            Side.DOWN,
            List.of("minecraft:bedrock"),
            SupportCondition.SturdyFace.DOES_NOT_MEET));
    registry.supportCondition(
        new SupportCondition(
            new Name("hook"), hook, Side.NORTH, List.of(), SupportCondition.SturdyFace.MEETS));
    registry.supportCondition(
        new SupportCondition(
            new Name("rim"),
            rim,
            Side.EAST,
            List.of("minecraft:bedrock"),
            SupportCondition.SturdyFace.MEETS));
  }

  private static Role role(Registry registry, String name) {
    return registry.role(new RoleDeclaration(new Name(name), SpatialClass.BODY, Scope.UNSCOPED));
  }

  private static void kind(Registry registry, String name, List<Member> members, Lowerer lowerer) {
    registry.elementKind(new ElementKind(new Name(name), members, List.of(), List.of(), lowerer));
  }
}
