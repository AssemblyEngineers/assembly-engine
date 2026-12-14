package fixture.roads.authoring;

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

/// An unused component whose registration can be observed. It writes its marker where the
/// `assembly.rolesMarker` property says, so a test that registers it in its own JVM owns the place,
/// and in the directory it runs in otherwise, which is the site's for a worker process.
public final class Tools implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    try {
      Files.writeString(
          Path.of(System.getProperty("assembly.rolesMarker", "roads-registered")), "registered");
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    registry.tool(
        new ToolDeclaration(new Name("unused"), List.of(new Name("road")), List.of(), new Drag()));
    registry.solver(
        new SolverDeclaration(new Name("unused"), List.of(new Name("road")), (_, _) -> null));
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
