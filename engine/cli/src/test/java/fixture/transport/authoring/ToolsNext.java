package fixture.transport.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A replacement part with a different catalog.
public final class ToolsNext implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("replacement"), List.of(new Name("rail")), List.of(), new Drag()));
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
