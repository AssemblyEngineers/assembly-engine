package fixture.earthworks.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Records each callback before delegating to the ordinary fixture session.
public final class ObservedTools implements Authoring {
  private static final int MAX_HEIGHT = 250;

  @Override
  public void register(AuthoringRegistry registry) {
    registry.tool(
        new ToolDeclaration(
            new Name("zeta"),
            List.of(new Name("slope"), new Name("bank")),
            List.of(new Handle(new Name("height"), List.of(Axis.Z, Axis.X), MAX_HEIGHT)),
            new Observed()));
  }

  /// Observes entry before a session receives the captured element.
  public static final class Observed implements Tool {
    private final Tools.Drag delegate = new Tools.Drag();

    @Override
    public Session begin(Element element) {
      record();
      return delegate.begin(element);
    }

    @Override
    public Session scratch(Name kind, Name element) {
      record();
      return delegate.scratch(kind, element);
    }

    private static void record() {
      try {
        Files.writeString(Path.of(System.getProperty("assembly.observedToolMarker")), "called");
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    }
  }
}
