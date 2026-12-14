package fixture.transport.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// A second component's authoring declarations.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    awaitRelease();
    registry.tool(
        new ToolDeclaration(new Name("track"), List.of(new Name("rail")), List.of(), new Drag()));
    registry.solver(
        new SolverDeclaration(new Name("route"), List.of(new Name("rail")), (_, _) -> null));
  }

  /// Lets a packaged test hold registration while the front handles another request.
  private static void awaitRelease() {
    Path gate = Path.of("hold-transport-registration");
    if (!Files.exists(gate)) return;
    try {
      Files.writeString(Path.of("transport-registration-waiting"), "waiting");
      for (int attempt = 0; attempt < 3000 && Files.exists(gate); attempt++) {
        Thread.sleep(10);
      }
      if (Files.exists(gate)) throw new IllegalStateException("registration release timed out");
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(failure);
    }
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
