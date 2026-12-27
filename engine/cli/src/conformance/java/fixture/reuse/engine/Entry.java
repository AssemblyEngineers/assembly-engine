package fixture.reuse.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// An item waits for the fixture solver's two-byte answer.
public final class Entry implements Component, Lowerer {
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("item"),
            List.of(
                Member.optional(new Name("mode"), Member.Type.INTEGER),
                Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    return List.of();
  }
}
