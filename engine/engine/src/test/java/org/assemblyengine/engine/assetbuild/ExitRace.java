package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.AssetsRequest;

/// The program of a process that builds one archive into a folder and then, as a second run writing
/// into the same folder would, creates the scratch name the first run's writer used, and exits. The
/// test that starts it checks whether that file survived the exit.
public final class ExitRace {
  /// The file a second run would hold.
  static final String OTHER = ".ae-assets-0.tmp";

  private ExitRace() {}

  /// Builds `out/a.zip` from the `client.jar` in the site given as the first argument.
  public static void main(String[] arguments) throws IOException {
    Path site = Path.of(arguments[0]);
    var request =
        new AssetsRequest("1.20.1", "client.jar", Optional.empty(), List.of(), "out/a.zip");

    new AssetsBuilder(site, Path.of(arguments[1])).build(request, (done, total) -> {});

    Files.writeString(site.resolve("out").resolve(OTHER), "the scratch of another run");
  }
}
