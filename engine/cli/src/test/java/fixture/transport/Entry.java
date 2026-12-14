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

/// A solver fixture with solved, raw and ordinary members.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("transport"),
            List.of(
                new Member(
                    new Name("answer"),
                    Member.Type.DATA_FILE,
                    Member.Presence.OPTIONAL,
                    List.of(),
                    List.of(),
                    Member.DataFileKind.SOLVED),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE),
                Member.optional(new Name("width"), Member.Type.INTEGER),
                Member.optional(
                    Member.records(
                        new Name("segments"),
                        Member.required(new Name("length"), Member.Type.INTEGER),
                        Member.optional(new Name("smooth"), Member.Type.INTEGER)))),
            List.of(),
            List.of(),
            new Empty()));
  }

  /// The solver fixture never writes cells.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
