package org.assemblyengine.cli;

import static org.assemblyengine.cli.SceneCases.canonical;
import static org.assemblyengine.cli.SceneCases.cases;
import static org.assemblyengine.cli.SceneCases.files;
import static org.assemblyengine.cli.SceneCases.json;
import static org.assemblyengine.cli.SceneCases.lay;
import static org.assemblyengine.cli.SceneCases.name;
import static org.assemblyengine.cli.SceneCases.text;
import static org.assemblyengine.cli.SceneCases.written;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.render.scene.DesignFacts;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs the cases of `engine/conformance/fixtures/scene-liquids`, as the fixtures' README lays them
/// out. A case is answered by the engine's tiles request on a copy of its site that holds the
/// archives of `inputs/` at the site's root, the stored snapshots of `inputs/snapshots/` in its
/// store and the stored registry dumps of `inputs/registries/` in its registry folder, with the
/// retained compile its `design.txt` states. The answer must be the case's result byte for byte,
/// the files the request wrote must be exactly the files of `expected/.ae/scene/`, and no other
/// file of the site, the tile of an earlier format that a case stores among them, may change. The
/// cases are found by their files, so a new one runs without a change here.
class SceneLiquidsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-liquids")
          .toAbsolutePath()
          .normalize();
  private static final Path INPUTS = FIXTURES.resolve("inputs");
  private static final Set<String> CASE_FILES =
      Set.of("case.txt", "request.json", "design.txt", "expected");

  @TempDir Path work;

  @TestFactory
  Stream<DynamicTest> everyCaseIsAnsweredAsItsFixtureSays() throws IOException {
    List<Path> cases = cases(FIXTURES, "request.json");
    // Every case of the fixtures, so that losing them cannot pass.
    assertTrue(cases.size() >= 18, "the cases found: " + cases.size());

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> request(directory)));
  }

  /// Answers one case's request and holds the answer and the site's files to the case.
  private void request(Path directory) throws Exception {
    Path site = Files.createDirectories(work.resolve(name(directory)));
    lay(directory, site, CASE_FILES);
    try (Stream<Path> inputs = Files.list(INPUTS)) {
      for (Path archive : inputs.filter(file -> file.toString().endsWith(".zip")).toList()) {
        Files.copy(archive, site.resolve(archive.getFileName().toString()));
      }
    }
    copyAll(INPUTS.resolve("snapshots"), Files.createDirectories(site.resolve(".ae/snapshots")));
    copyAll(INPUTS.resolve("registries"), Files.createDirectories(site.resolve(".ae/registry")));
    Map<String, String> before = files(site);

    JsonObject request = json(directory.resolve("request.json"));
    Path facts = directory.resolve("design.txt");
    RetainedCompile retained =
        DesignFacts.read(Files.exists(facts) ? Files.readAllLines(facts) : List.of());
    SceneReply reply = new Engine(site).sceneTiles(request.members().get("params"), retained);

    Path expected = directory.resolve("expected");
    var result = assertInstanceOf(SceneReply.Result.class, reply, "the request is not refused");
    assertEquals(text(expected.resolve("result.json")), canonical(result.value()), "result");

    Map<String, String> wanted = new TreeMap<>(before);
    wanted.putAll(written(expected));
    assertEquals(wanted, files(site), "the files of the site after the request");
  }

  private static void copyAll(Path from, Path to) throws IOException {
    try (Stream<Path> files = Files.list(from)) {
      for (Path file : files.toList()) {
        Files.copy(file, to.resolve(file.getFileName().toString()));
      }
    }
  }
}
