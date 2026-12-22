package fixture.loweredsweep.engine;

import fixture.loweredsweep.shared.Arch;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// An arch whose solver checks its own cells, and a post for the arch's slot. The arch refuses to
/// lower until it has an answer, which is what makes a stale solve pick it up.
public final class Entry implements Component, Lowerer {
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("arch"), List.of(Member.solvedDataFile(ANSWER)), List.of(), List.of(), this));
    registry.partKind(new PartKind(new Name("post"), List.of(), new Post()));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    try {
      element.dataFile(ANSWER);
    } catch (IllegalStateException absent) {
      throw new LoweringRefusal("missing_solution");
    }
    return Arch.forms();
  }
}
