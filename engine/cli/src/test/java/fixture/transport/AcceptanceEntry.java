package fixture.transport;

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

/// Declares a solved member whose lowerer checks the accepted payload.
public final class AcceptanceEntry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("transport"),
            List.of(
                Member.solvedDataFile(new Name("answer")),
                Member.solvedDataFile(new Name("mesh")),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE),
                Member.optional(Member.peerArea(new Name("area"))),
                Member.optional(new Name("replant_from"), Member.Type.BOX),
                Member.optional(
                    Member.records(
                        new Name("areas"),
                        Member.optional(Member.peerArea(new Name("box"))),
                        Member.optional(new Name("sample"), Member.Type.BOX))),
                Member.optional(new Name("width"), Member.Type.INTEGER)),
            List.of(),
            List.of(),
            new CheckPayload()));
  }

  /// Refuses an accepted file unless its solved member exposes the solver's payload.
  public static final class CheckPayload implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      Name answer = new Name("answer");
      if (element.has(answer)) {
        var bytes = element.dataFile(answer);
        if (bytes.remaining() != 3 || bytes.get() != 1 || bytes.get() != 2 || bytes.get() != 3) {
          throw new IllegalStateException("unexpected solved payload");
        }
      }

      Name mesh = new Name("mesh");
      Name width = new Name("width");
      if (element.has(mesh)
          && element.has(width)
          && element.dataFile(mesh).get() != element.integer(width)) {
        throw new LoweringRefusal("stale_solution");
      }
      return List.of();
    }
  }
}
