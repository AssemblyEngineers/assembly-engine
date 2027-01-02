package org.assemblyengine.build.fixtures;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/// Proves operation observation against packaged engine classes and refusing inputs.
final class LspOperationControls {
  private static final Set<String> EXPECTED =
      Set.of(
          "org.assemblyengine.engine.Engine#apply",
          "org.assemblyengine.engine.Engine#rollBack",
          "org.assemblyengine.engine.Engine#rollBackStages",
          "org.assemblyengine.engine.Engine#check",
          "org.assemblyengine.engine.apply.Applier#apply",
          "org.assemblyengine.engine.apply.Rollbacker#rollBack",
          "org.assemblyengine.engine.apply.Rollbacker#rollBackStages",
          "org.assemblyengine.engine.apply.Verifier#verify",
          "org.assemblyengine.engine.sync.SyncClient#send",
          "org.assemblyengine.engine.Engine#check@virtual");

  private LspOperationControls() {}

  /// Requires every operation boundary to fire before accepting an empty observation.
  static List<String> verify(Path engine, Path site, Duration timeout) throws Exception {
    Files.createDirectories(site);
    String classes =
        Path.of(
                LspOperationControl.class
                    .getProtectionDomain()
                    .getCodeSource()
                    .getLocation()
                    .toURI())
            .toString();
    String classpath =
        String.join(
            File.pathSeparator,
            List.of(
                classes,
                engine.resolve("engine/build/libs/engine.jar").toString(),
                engine.resolve("canonical-json/build/libs/canonical-json.jar").toString(),
                engine.resolve("extension-api/build/libs/extension-api.jar").toString(),
                engine.resolve("sync-protocol/build/libs/sync-protocol.jar").toString(),
                engine.resolve("world/build/libs/world.jar").toString(),
                // Windows has no path with a star in its name.
                engine.resolve("cli/build/library-jars") + "/*"));
    String executable = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    List<String> command =
        List.of(executable, "-cp", classpath, LspOperationControl.class.getName(), site.toString());

    List<String> observed;
    try (var observer = new LspOperationObserver(command, site, timeout)) {
      Process process = observer.process();
      if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new IOException("operation controls timed out");
      }

      observed = observer.entries();
      if (process.exitValue() != 0) {
        throw new IOException(
            "operation controls exited "
                + process.exitValue()
                + ": "
                + new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8));
      }

      var missing = new HashSet<>(EXPECTED);
      missing.removeAll(observed);
      if (!missing.isEmpty()) {
        throw new IOException(
            "operation observer missed controls: " + missing + "; observed " + observed);
      }
      long stages =
          observed.stream()
              .filter("org.assemblyengine.engine.apply.Rollbacker#rollBackStages"::equals)
              .count();
      if (stages != 2) {
        throw new IOException("operation observer missed rollback stage calls: " + observed);
      }
    }

    try (var process =
        new LspRuntimeProcess(command, site, timeout, LspRuntimeProcess.Observation.REQUIRED)) {
      try {
        process.requireExit(0);
      } catch (IOException failure) {
        if (failure.getMessage().startsWith("server entered forbidden operations:")) {
          return observed;
        }
        throw failure;
      }
    }
    throw new IOException("runtime process accepted forbidden operations");
  }
}
