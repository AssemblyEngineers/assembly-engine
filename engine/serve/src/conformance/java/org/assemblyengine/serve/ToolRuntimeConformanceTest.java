package org.assemblyengine.serve;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.build.fixtures.ToolRuntimeReplay;
import org.assemblyengine.cli.WorkerListFixtures;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Replays tool contract cases through the packaged command.
class ToolRuntimeConformanceTest {
  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> insertionCases() throws Exception {
    Path engine = Path.of(System.getProperty("assembly.engineDir"));
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"), "tool-insertion");
    List<String> expected =
        List.of(
            "append",
            "between",
            "empty",
            "limit-high",
            "limit-low",
            "move-high",
            "move-low",
            "move-range-high",
            "move-range-low");
    try (var paths = Files.list(fixtures)) {
      List<String> found =
          paths
              .filter(Files::isDirectory)
              .map(path -> path.getFileName().toString())
              .sorted()
              .toList();
      if (!found.equals(expected)) throw new AssertionError("tool insertion cases: " + found);
    }
    return expected.stream()
        .map(name ->
            DynamicTest.dynamicTest(
                "insertion " + name,
                () -> {
                  Path site = site("insertion-" + name);
                  ToolRuntimeReplay.insertion(engine, site, fixtures.resolve(name));
                }));
  }

  @TestFactory
  Stream<DynamicTest> failureCases() throws Exception {
    Path engine = Path.of(System.getProperty("assembly.engineDir"));
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"), "tool-failure");
    List<String> expected =
        List.of(
            "failed-begin",
            "failed-move-queued",
            "failed-scratch",
            "initial-proposal",
            "initial-state",
            "invalid-commit",
            "issued-id-restart",
            "later-failure",
            "later-state",
            "throwing-cancel",
            "valid");
    try (var paths = Files.list(fixtures)) {
      List<String> found =
          paths
              .filter(Files::isDirectory)
              .map(path -> path.getFileName().toString())
              .sorted()
              .toList();
      if (!found.equals(expected)) throw new AssertionError("tool failure cases: " + found);
    }
    return expected.stream()
        .map(name ->
            DynamicTest.dynamicTest(
                "failure " + name,
                () ->
                    ToolRuntimeReplay.failure(
                        engine, site("failure-" + name), fixtures.resolve(name))));
  }

  @TestFactory
  Stream<DynamicTest> dispatchCases() throws Exception {
    Path engine = Path.of(System.getProperty("assembly.engineDir"));
    Path fixtures = Path.of(System.getProperty("assembly.fixtureRoot"), "tool-dispatch");
    try (var paths = Files.list(fixtures)) {
      List<String> found =
          paths
              .filter(Files::isDirectory)
              .map(path -> path.getFileName().toString())
              .sorted()
              .toList();
      if (!found.equals(List.of("trace")))
        throw new AssertionError("tool dispatch cases: " + found);
    }
    return Stream.of(
        DynamicTest.dynamicTest(
            "dispatch trace",
            () ->
                ToolRuntimeReplay.dispatch(
                    engine, site("dispatch-trace"), fixtures.resolve("trace"))));
  }

  private Path site(String name) throws Exception {
    Path site = Files.createDirectory(temporary.resolve(name));
    var mapping = WorkerListFixtures.install(site, WorkerListFixtures.Variant.REPLAY);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"fixture.earthworks\":\""
            + mapping.get("fixture.earthworks")
            + "\"},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        "site hall {\n  language = 1\n  uses = [\"fixture.earthworks\"]\n  dimension = \"minecraft:overworld\"\n  bounds = { min = [0, 0, 0] max = [15, 15, 15] }\n}\n");
    Files.writeString(site.resolve("bank.ae"), "bank bank1 { width = 41 }\n");
    return site;
  }
}
