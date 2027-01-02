package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.plan.Planner;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.store.SnapshotCache;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.ObjectMapper;

/// Copy the first run's report to the sibling `base` directory to replay the actual old jar and
/// saved answer. Hold the build identity fixed because the manifest records it separately.
class FieldNamesCompatibilityConformanceTest {
  static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"), "field-names");
  private static final Path REPORT = Path.of("build/reports/field-names");
  private static final Path BASE = REPORT.resolve("base");
  static final Path CURRENT = REPORT.resolve("current");
  static final String COMPONENT = "fixture.presence";
  private static final String ANSWER = "bay/data/solved/ring.answer";

  @TempDir Path temporary;

  @Test
  void aMissingTargetStillCountsAsPresentForAnOldSolver() throws Exception {
    check("missing", (byte) 1);
  }

  @Test
  void anOmittedTargetStaysAbsent() throws Exception {
    check("omitted", (byte) 0);
  }

  private void check(String fixture, byte expected) throws Exception {
    var root = temporary.toRealPath();
    var report = Files.createDirectories(CURRENT.resolve(fixture));
    var base = BASE.resolve(fixture);
    var jar =
        Files.exists(BASE)
            ? Files.readAllBytes(base.resolve("component.jar"))
            : component("Entry", "0.5.32");
    Files.write(report.resolve("component.jar"), jar);
    install(root, jar, fixture);
    var run = solve(root);
    assertEquals(0, run.status(), run::printed);
    assertFalse(run.printed().contains("AE2540"), run::printed);
    accept(root, run);
    var answer = Files.readAllBytes(root.resolve(ANSWER));
    assertArrayEquals(new byte[] {expected}, SolvedData.read(answer).orElseThrow().payload());
    Files.write(report.resolve("answer"), answer);
    if (Files.exists(BASE)) {
      var old = Files.readAllBytes(base.resolve("answer"));
      assertArrayEquals(old, answer);
      Files.write(root.resolve(ANSWER), old);
    }

    var inputs = StaleRun.inputs(root);
    var planner = planner(root);
    var editor = planner.editor(inputs, Map.of());
    var ring =
        editor.bound().orElseThrow().elements().stream()
            .filter(element -> element.name().equals("bay.ring"))
            .findFirst()
            .orElseThrow();
    assertEquals(SolveState.CURRENT, ring.solved().get("answer"), editor::toString);
    var outcome = planner.plan(inputs.snapshot().orElseThrow(), inputs.registry().orElseThrow());
    var planned =
        (Planned) assertInstanceOf(Outcome.Done.class, outcome, outcome::toString).value();
    assertEquals(List.of(), planned.findings());
    var hashes = hashes(root, planned, Fingerprint.of(jar), answer);
    Files.write(report.resolve("hashes.txt"), hashes);
    if (Files.exists(BASE)) assertEquals(Files.readAllLines(base.resolve("hashes.txt")), hashes);
  }

  static void install(Path root, byte[] jar, String fixture) throws IOException {
    var store = PendingSolveSite.installWorld(root, "\"" + COMPONENT + "\"");
    var fingerprint = Fingerprint.of(jar);
    Files.write(
        Files.createDirectories(store.resolve("components")).resolve(fingerprint.digits() + ".jar"),
        jar);
    Files.writeString(
        root.resolve("world.lock"),
        "{\"components\":{\"" + COMPONENT + "\":\"" + fingerprint.text() + "\"},\"libraries\":{}}");
    Files.copy(FIXTURES.resolve(fixture + ".ae"), root.resolve("bay/sound.ae"));
  }

  static CaseFiles.Run solve(Path root) throws IOException {
    var inputs = StaleRun.inputs(root);
    var snapshot = inputs.snapshot().orElseThrow();
    var commands = new BuilderSite(root);
    var args =
        commands.stored(
            snapshot.digits(),
            "--json",
            "solve",
            "ring",
            "--component",
            COMPONENT,
            "--solver",
            "sound");
    return CaseFiles.run(args, root);
  }

  static void accept(Path root, CaseFiles.Run run) throws IOException {
    var result = new ObjectMapper().readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    WorldSolverFixture.accept(root, result);
  }

  static Planner planner(Path root) throws IOException {
    return new Planner(
        WorldLayout.open(root), "test", new ComponentRegistry.Session(), new SnapshotCache());
  }

  private static List<String> hashes(Path root, Planned plan, Fingerprint jar, byte[] answer)
      throws IOException {
    var lines = new ArrayList<String>();
    lines.add("component " + jar.text());
    lines.add("answer " + Fingerprint.of(answer).text());
    lines.add("payload " + Fingerprint.of(SolvedData.read(answer).orElseThrow().payload()).text());
    lines.add("plan " + plan.planId());
    CaseFiles.read(root.resolve(plan.path()))
        .forEach((path, bytes) -> lines.add(path + " " + Fingerprint.of(bytes).text()));
    return lines;
  }

  static byte[] component(String entry, String api) throws IOException {
    var descriptor =
        """
        {"id":"fixture.presence","api":"%s","requires":[],"exports":[],
         "entry":"fixture.presence.engine.%s","authoring":{"api":"0.2.1",
         "entry":"fixture.presence.authoring.Entry","exports":[]}}
        """
            .formatted(api, entry);
    var authoring = FixtureZip.write(List.of(compiled("authoring/Entry")));
    var classes = new ArrayList<FixtureZip.Entry>();
    classes.add(compiled("engine/Entry"));
    classes.add(compiled("engine/Entry$Writer"));
    if (!entry.equals("Entry")) classes.add(compiled("engine/" + entry));
    classes.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    classes.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    return FixtureZip.write(classes);
  }

  private static FixtureZip.Entry compiled(String part) throws IOException {
    String path = "fixture/presence/" + part + ".class";
    try (var input =
        Objects.requireNonNull(
            FieldNamesCompatibilityConformanceTest.class.getResourceAsStream("/" + path), path)) {
      return new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes()));
    }
  }
}
