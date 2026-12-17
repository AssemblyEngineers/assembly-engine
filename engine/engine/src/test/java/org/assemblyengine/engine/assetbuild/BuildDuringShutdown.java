package org.assemblyengine.engine.assetbuild;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.engine.command.AssetsRequest;

/// The program of a process whose shutdown has begun, held open for a while by a slow hook of its
/// own, and whose main thread, as that of an interrupted `ae`, goes on to build an archive. The
/// test that starts it checks that the build finishes.
public final class BuildDuringShutdown {
  private static final long SHUTDOWN_MILLIS = 2_000;
  private static final long HEAD_START_MILLIS = 300;

  private BuildDuringShutdown() {}

  /// Builds `out/a.zip` from the `client.jar` of the site given as the first argument.
  public static void main(String[] arguments) throws IOException, InterruptedException {
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(() -> {
              try {
                Thread.sleep(SHUTDOWN_MILLIS);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
            }));
    new Thread(() -> System.exit(0)).start();
    Thread.sleep(HEAD_START_MILLIS);

    var request =
        new AssetsRequest("1.20.1", "client.jar", Optional.empty(), List.of(), "out/a.zip");
    var outcome =
        new AssetsBuilder(Path.of(arguments[0]), Path.of(arguments[1]))
            .build(request, (done, total) -> {});

    System.out.println("built " + outcome.getClass().getSimpleName());
  }
}
