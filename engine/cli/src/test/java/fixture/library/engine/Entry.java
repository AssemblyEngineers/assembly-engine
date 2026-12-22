package fixture.library.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Registers a kind whose element names a data file.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(Member.optional(new Name("file"), Member.Type.DATA_FILE)),
            List.of(),
            List.of(),
            new Empty()));
  }

  /// Keeps the declaration independent of the file's bytes.
  public static final class Empty implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      return List.of();
    }
  }
}
