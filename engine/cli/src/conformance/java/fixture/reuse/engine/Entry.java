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
  private static int registrations;
  private static int lowerings;

  /// A part can reach its own component's engine classes, including their mutable static state.
  public static void checkFresh() {
    if (registrations != 1 || lowerings != 0)
      throw new IllegalStateException("reused engine state");
    lowerings++;
  }

  @Override
  public void register(Registry registry) {
    registrations++;
    registry.elementKind(
        new ElementKind(
            new Name("item"),
            List.of(
                Member.optional(new Name("mode"), Member.Type.INTEGER),
                Member.optional(new Name("source"), Member.Type.ELEMENT),
                Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    lowerings++;
    if (!element.has(ANSWER)) throw new LoweringRefusal("missing_solution");
    return List.of();
  }
}
