package fixture.infrastructure.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// The authoring part of a used component that registers no kind.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("middle"), List.of(new Name("support")), List.of(), new Drag()));
    registry.solver(
        new SolverDeclaration(new Name("middle"), List.of(new Name("support")), (_, _) -> null));
  }

  /// The lists do not open sessions.
  public static final class Drag implements Tool {
    @Override
    public Session begin(Element element) {
      throw new UnsupportedOperationException();
    }

    @Override
    public Session scratch(Name kind, Name element) {
      throw new UnsupportedOperationException();
    }
  }
}
