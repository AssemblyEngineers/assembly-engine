package fixture.thrower.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;

/// An entry that loads once in a world and throws every time after. A stale solve loads the parts
/// for its list and again for each job, so this one fails only once a job has been offered to it.
public final class Once implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    // A file, because nothing a process holds is sure to outlast one request of the worker.
    try {
      Files.createFile(Path.of(System.getProperty("user.dir"), "registered-once"));
    } catch (IOException failed) {
      throw new UncheckedIOException("quoted-by-the-extension", failed);
    }
  }
}
