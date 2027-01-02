package org.assemblyengine.build.fixtures;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;

/// Replays the runtime fixtures against the built CLI modules, each case in a JVM of its own.
public final class LspRuntimeConformance {
  /// The limit on each wait on a spawned JVM: every read of a message, every write, and the wait
  /// for the process to exit. A passing case waits many times and has no limit as a whole. Only a
  /// hung process reaches the limit: a busy machine running several builds at once can take far
  /// longer than a quiet one.
  static final Duration TIMEOUT = Duration.ofSeconds(120);

  private LspRuntimeConformance() {}

  /// One test for the forbidden-operation controls, one for the superseded running compiles and one
  /// per fixture case, so a failure names the case and the others still run.
  public static Stream<DynamicTest> tests(Path engineDir) throws IOException {
    Path engine = engineDir.toAbsolutePath();
    var controls =
        DynamicTest.dynamicTest(
            "forbidden-operation controls",
            () ->
                inTemporary(
                    "ae-lsp-operation-controls-",
                    temporary ->
                        LspOperationControls.verify(engine, temporary.resolve("site"), TIMEOUT)));
    var running =
        DynamicTest.dynamicTest(
            "superseded running compiles",
            () ->
                inTemporary(
                    "ae-lsp-running-compile-",
                    temporary -> LspRunningCompile.verify(engine, temporary)));
    Stream<DynamicTest> cases =
        LspRuntimeCases.enumerate(FixtureRoots.fromEngine(engine)).stream()
            .map(fixture ->
                DynamicTest.dynamicTest(
                    fixture.getFileName().toString(),
                    () ->
                        inTemporary(
                            "ae-lsp-replay-",
                            temporary -> replay(engine, fixture, temporary.resolve("site")))));
    return Stream.concat(Stream.of(controls, running), cases);
  }

  /// Replays one case against the packaged server, observing its operation entries.
  private static void replay(Path engine, Path fixture, Path site) throws Exception {
    if (fixture.getFileName().toString().equals("no-place")) {
      missingWorld(engine, fixture, site.resolveSibling("missing"), false);
      var command = new ArrayList<>(command(engine, fixture));
      String classes =
          Path.of(LegacyEditor.class.getProtectionDomain().getCodeSource().getLocation().toURI())
              .toString();
      command.set(1, "-cp");
      command.set(
          2,
          classes
              + File.pathSeparator
              + command.get(2)
              + File.pathSeparator
              // Windows has no path with a star in its name.
              + engine.resolve("cli/build/library-jars")
              + "/*");
      command.remove(3);
      command.set(3, LegacyEditor.class.getName());
      LspRuntimeReplay.run(
          engine.getParent(),
          fixture,
          site,
          command,
          TIMEOUT,
          LspRuntimeProcess.Observation.REQUIRED);
      return;
    }
    LspRuntimeReplay.run(
        engine.getParent(),
        fixture,
        site,
        command(engine, fixture),
        TIMEOUT,
        LspRuntimeProcess.Observation.REQUIRED);
  }

  /// Both packaged fronts refuse a missing world, before accepting any design buffers.
  static void missingWorld(Path engine, Path fixture, Path site, boolean serve) throws Exception {
    LspRuntimeCases.materialize(FixtureRoots.fromEngine(engine), fixture, site);
    var before = LspRuntimeCases.contents(site);
    var command = command(engine, fixture, serve ? "serve" : "lsp");
    try (var process = new LspRuntimeProcess(command, site, TIMEOUT)) {
      if (serve) {
        process.requireExit(1);
        if (!process
            .diagnostics()
            .strip()
            .equals(
                "There is no world in this folder or above it. Go to the folder of your world, or"
                    + " start one with `ae world create`.")) {
          throw new IOException("Unexpected missing-world refusal: " + process.diagnostics());
        }
      } else {
        process.sendAll(
            List.of(LspRuntimeCases.lines(fixture.resolve("client.jsonl"), site).getFirst()));
        LspRuntimeComparison.requireEqual(
            "{\"id\":1,\"jsonrpc\":\"2.0\",\"error\":{\"code\":-32602,\"message\":\"Expected a regular file.\"}}",
            process.read().orElseThrow());
      }
    }
    if (!before.equals(LspRuntimeCases.contents(site)))
      throw new IOException("Missing world changed");
  }

  /// The original missing-site diagnostic belongs to the legacy editor entry point. This subprocess
  /// keeps the same framed comparison and operation observer as the world cases.
  public static final class LegacyEditor {
    public static void main(String[] args) throws Exception {
      Class<?> prefix = Class.forName("org.assemblyengine.engine.command.DigestPrefix");
      var constructor = prefix.getConstructor(String.class);
      Class<?> inputs = Class.forName("org.assemblyengine.engine.editor.EditorInputs");
      var selection =
          inputs
              .getConstructor(java.util.Optional.class, java.util.Optional.class)
              .newInstance(
                  java.util.Optional.of(constructor.newInstance(args[2])),
                  java.util.Optional.of(constructor.newInstance(args[4])));
      var server = Class.forName("org.assemblyengine.lsp.LspServer");
      int status =
          (int)
              server
                  .getMethod("run", java.io.InputStream.class, java.io.OutputStream.class, inputs)
                  .invoke(null, System.in, System.out, selection);
      if (status != 0) throw new IOException("Original editor exited " + status);
    }
  }

  /// A body that works in a temporary directory.
  private interface Body {
    void run(Path temporary) throws Exception;
  }

  /// Runs the body in a fresh temporary directory and deletes the directory afterwards.
  private static void inTemporary(String prefix, Body body) throws Exception {
    Path temporary = Files.createTempDirectory(prefix);
    try {
      body.run(temporary);
    } finally {
      remove(temporary);
    }
  }

  /// Builds the modular CLI command with the fixture's selected stored inputs.
  static List<String> command(Path engine, Path fixture) throws IOException {
    return command(engine, fixture, "lsp");
  }

  /// Builds the modular CLI command of `ae <word>`, `lsp` or `serve`, with the fixture's selected
  /// stored inputs.
  static List<String> command(Path engine, Path fixture, String word) throws IOException {
    Path staging = Files.createTempDirectory("ae-lsp-selectors-");
    try {
      var scenario =
          LspRuntimeCases.materialize(
              FixtureRoots.fromEngine(engine), fixture, staging.resolve("site"));
      Path stagedSite = staging.resolve("site");
      var selected = LspRuntimeCases.selected(scenario);
      var options = new ArrayList<String>();
      if (selected.snapshot()) {
        options.add("--snapshot");
        options.add(LspRuntimeCases.selector(stagedSite.resolve(".ae/snapshots")));
      }
      if (selected.registry()) {
        options.add("--registry");
        options.add(LspRuntimeCases.selector(stagedSite.resolve(".ae/registry")));
      }
      var command = new ArrayList<>(cli(engine));
      command.add(word);
      command.addAll(options);
      return List.copyOf(command);
    } finally {
      remove(staging);
    }
  }

  /// The command that runs the packaged `ae` from the built jars, before its arguments.
  static List<String> cli(Path engine) {
    String modulePath =
        String.join(
            File.pathSeparator,
            List.of(
                engine.resolve("cli/build/libs/cli.jar").toString(),
                engine.resolve("authoring/build/libs/authoring.jar").toString(),
                engine.resolve("authoring-api/build/libs/authoring-api.jar").toString(),
                engine.resolve("lsp/build/libs/lsp.jar").toString(),
                engine.resolve("serve/build/libs/serve.jar").toString(),
                engine.resolve("workspace/build/libs/workspace.jar").toString(),
                engine.resolve("engine/build/libs/engine.jar").toString(),
                engine.resolve("canonical-json/build/libs/canonical-json.jar").toString(),
                engine.resolve("extension-api/build/libs/extension-api.jar").toString(),
                engine.resolve("logging/build/libs/logging.jar").toString(),
                engine.resolve("sync-protocol/build/libs/sync-protocol.jar").toString(),
                engine.resolve("world/build/libs/world.jar").toString(),
                engine.resolve("cli/build/library-jars").toString()));
    String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    return List.of(
        java,
        "--module-path",
        modulePath,
        "--module",
        "org.assemblyengine.cli/org.assemblyengine.cli.Main");
  }

  /// Deletes only a temporary tree created for a fixture run.
  private static void remove(Path root) throws IOException {
    try (Stream<Path> paths = Files.walk(root)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
