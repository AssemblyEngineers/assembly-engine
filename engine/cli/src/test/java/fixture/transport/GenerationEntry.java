package fixture.transport;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Read;

/// Declares the inputs observed by the generation fixture.
public final class GenerationEntry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("transport"),
            List.of(
                Member.solvedDataFile(new Name("answer")),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE),
                Member.optional(new Name("width"), Member.Type.INTEGER),
                Member.optional(new Name("length"), Member.Type.INTEGER),
                Member.optional(new Name("target"), Member.Type.ELEMENT),
                Member.optional(new Name("dependency"), Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfDigest(new Name("dependency"))),
            new Empty()));
    registry.settings(
        new SettingsDeclaration(
            new Name("transport_settings"),
            List.of(Member.optional(new Name("limit"), Member.Type.INTEGER))));
  }

  /// The observed elements do not produce cells.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
