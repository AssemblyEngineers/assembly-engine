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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.render.scene.DesignFacts;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs the cases of `engine/conformance/fixtures/scene-tiles`, as the fixtures' README lays them
/// out. A tile or design cells case is answered by the engine's scene requests, with the retained
/// compile its `design.txt` states, on a copy of its site that holds the archives of `inputs/` at
/// the site's root and the stored snapshots of `inputs/snapshots/` in its store: the answer must be
/// the case's result or error byte for byte, the files the request wrote must be exactly the files
/// of `expected/.ae/scene/` and of `expected/files.txt`, and no other file of the site, through a
/// symbolic link or not, may change. A prune case runs its command line through `ae` on a copy of
/// its site: what it prints and its exit status must be the case's outcome, its findings the case's
/// `findings.txt`, and the files left must be the site's less exactly those the outcome names as
/// removed. The cases are found by their files, so a new one runs without a change here.
class SceneTilesConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles")
          .toAbsolutePath()
          .normalize();
  private static final Path INPUTS = FIXTURES.resolve("inputs");
  private static final String RETAINED_ID = "0123456789abcdef".repeat(4);
  private static final Set<String> CASE_FILES =
      Set.of("case.txt", "request.json", "design.txt", "findings.txt", "command.txt", "expected");
  private static final String TILES_METHOD = "ae/scene/tiles";
  private static final String CELLS_METHOD = "ae/scene/designCells";

  @TempDir Path work;

  @TestFactory
  Stream<DynamicTest> everyRequestCaseIsAnsweredAsItsFixtureSays() throws IOException {
    List<Path> cases = cases(FIXTURES, "request.json");
    // Every tile and design cells case of the fixtures, so that losing them cannot pass.
    assertTrue(cases.size() >= 105, "the request cases found: " + cases.size());

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> request(directory)));
  }

  @TestFactory
  Stream<DynamicTest> retainedSceneAvailability() throws IOException {
    Path rows = FIXTURES.resolveSibling("serve").resolve("scene-availability/scene.jsonl");
    List<String> lines = Files.readAllLines(rows);
    assertTrue(!lines.isEmpty(), rows::toString);
    return IntStream.range(0, lines.size())
        .mapToObj(index -> {
          int line = index + 1;
          return dynamicTest(
              "scene-availability/scene.jsonl:" + line,
              () -> availability(line, json(lines.get(index))));
        });
  }

  private void availability(int line, JsonObject row) throws IOException, InterruptedException {
    // A previous row's tile would turn a fresh build into a cache hit.
    Path site = Files.createDirectory(work.resolve("scene-availability-" + line));
    copyInputs(site);
    String availability = ((JsonString) row.members().get("availability")).value();
    RetainedCompile retained =
        switch (availability) {
          case "LEGACY" -> new RetainedCompile.Unknown(RETAINED_ID, false, Map.of());
          case "NO_LOWERING" ->
              new RetainedCompile.Bound(RETAINED_ID, false, Map.of(), Optional.empty());
          case "PRESENT" ->
              new RetainedCompile.Bound(
                  RETAINED_ID,
                  false,
                  Map.of(),
                  Optional.of(LazyDesign.of(new DesignCells(List.of()))));
          default -> throw new AssertionError("unknown scene availability: " + availability);
        };
    var request = (JsonObject) row.members().get("request");
    SceneReply reply = answer(new Engine(site), request, retained);
    JsonObject response =
        switch (reply) {
          case SceneReply.Result result -> new JsonObject(Map.of("result", result.value()));
          case SceneReply.Refused refused -> new JsonObject(Map.of("error", refused.error()));
        };
    assertEquals(row.members().get("response"), response, request::toString);
  }

  @TestFactory
  Stream<DynamicTest> everyPruneCaseEndsAsItsFixtureSays() throws IOException {
    List<Path> cases = cases(FIXTURES, "command.txt");
    assertTrue(cases.size() >= 16, "the prune cases found: " + cases.size());

    return cases.stream().map(directory -> dynamicTest(name(directory), () -> prune(directory)));
  }

  /// Answers one request case and holds the answer and the site's files to the case.
  private void request(Path directory) throws IOException, InterruptedException {
    Path site = Files.createDirectories(work.resolve(name(directory)));
    lay(directory, site, CASE_FILES);
    copyInputs(site);
    Map<String, String> before = files(site);

    JsonObject request = json(directory.resolve("request.json"));
    Path facts = directory.resolve("design.txt");
    RetainedCompile retained =
        DesignFacts.read(Files.exists(facts) ? Files.readAllLines(facts) : List.of());
    SceneReply reply = answer(new Engine(site), request, retained);

    Path expected = directory.resolve("expected");
    switch (reply) {
      case SceneReply.Result result ->
          assertEquals(text(expected.resolve("result.json")), canonical(result.value()), "result");
      case SceneReply.Refused refused ->
          assertEquals(text(expected.resolve("error.json")), canonical(refused.error()), "error");
    }

    Map<String, String> wanted = new TreeMap<>(before);
    wanted.putAll(written(expected));
    assertEquals(wanted, files(site), "the files of the site after the request");
  }

  private static void copyInputs(Path site) throws IOException {
    try (Stream<Path> inputs = Files.list(INPUTS)) {
      for (Path archive : inputs.filter(file -> file.toString().endsWith(".zip")).toList()) {
        Files.copy(archive, site.resolve(archive.getFileName().toString()));
      }
    }
    Path store = Files.createDirectories(site.resolve(".ae/snapshots"));
    try (Stream<Path> snapshots = Files.list(INPUTS.resolve("snapshots"))) {
      for (Path snapshot : snapshots.toList()) {
        Files.copy(snapshot, store.resolve(snapshot.getFileName().toString()));
      }
    }
  }

  private static SceneReply answer(Engine engine, JsonObject request, RetainedCompile retained)
      throws EngineIoException, InterruptedException {
    JsonValue params = request.members().get("params");
    return switch (((JsonString) request.members().get("method")).value()) {
      case TILES_METHOD -> engine.sceneTiles(params, retained);
      case CELLS_METHOD -> engine.designCells(params, retained);
      default -> throw new AssertionError("no scene request: " + request);
    };
  }

  /// Runs one prune case and holds what it printed, how it ended and the site's files to the case.
  private void prune(Path directory) throws IOException {
    Path site = Files.createDirectories(work.resolve(name(directory)));
    lay(directory, site, CASE_FILES);
    CaseFiles.world(site, "minecraft:overworld");
    Path original = site.resolve(".ae/scene");
    if (Files.exists(original, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
      Files.move(original, site.resolve(".ae-world/scene"));
    }
    Map<String, String> before = files(site);

    List<String> arguments =
        Arrays.asList(text(directory.resolve("command.txt")).strip().split(" "));
    CaseFiles.Run run = CaseFiles.run(arguments, site);

    String outcome =
        text(directory.resolve("expected").resolve("outcome.txt"))
            .replace(".ae/scene", ".ae-world/scene");
    assertEquals(outcome, run.out() + "exit " + run.status() + "\n", "printed and exit status");
    assertEquals(findings(directory), printedFindings(arguments, run), "findings");

    Map<String, String> wanted = new TreeMap<>(before);
    removed(arguments, run.out()).forEach(wanted::remove);
    assertEquals(wanted, files(site), "the files of the site after the prune");
  }

  /// The paths a prune that ran says it removed: none for a dry run.
  private static List<String> removed(List<String> arguments, String out) throws IOException {
    if (arguments.contains("--dry-run")) {
      return List.of();
    }

    var removed = new ArrayList<String>();
    for (String line : out.lines().toList()) {
      if (line.startsWith("remove ")) {
        removed.add(line.substring("remove ".length()));
      } else if (line.startsWith("{")
          && json(line).members().get("paths") instanceof JsonArray paths) {
        paths.elements().forEach(path -> removed.add(((JsonString) path).value()));
      }
    }
    return removed;
  }

  /// The findings a prune printed, as `findings.txt` states them: the finding lines of either
  /// stream, and the findings of a `refused` event.
  private static List<String> printedFindings(List<String> arguments, CaseFiles.Run run)
      throws IOException {
    var found = new ArrayList<>(CaseFiles.printedFindings(run.printed()));
    if (!arguments.contains("--json")) {
      return found;
    }

    for (String line : run.out().lines().toList()) {
      if (json(line).members().get("findings") instanceof JsonArray findings) {
        for (JsonValue finding : findings.elements()) {
          var members = ((JsonObject) finding).members();
          found.add(
              ((JsonString) members.get("code")).value()
                  + " "
                  + ((JsonString) members.get("cause")).value()
                  + " - -");
        }
      }
    }
    return found;
  }

  private static List<String> findings(Path directory) throws IOException {
    Path file = directory.resolve("findings.txt");
    return Files.exists(file) ? CaseFiles.lines(file) : List.of();
  }
}
