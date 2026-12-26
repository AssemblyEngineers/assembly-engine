package org.assemblyengine.cli;

import static org.assemblyengine.engine.plan.SolverInputSites.array;
import static org.assemblyengine.engine.plan.SolverInputSites.binding;
import static org.assemblyengine.engine.plan.SolverInputSites.parse;
import static org.assemblyengine.engine.plan.SolverInputSites.position;
import static org.assemblyengine.engine.plan.SolverInputSites.text;
import static org.assemblyengine.engine.plan.SolverInputSites.world;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.OfferedSolver;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.BiomeFixtureTiles;
import org.assemblyengine.engine.plan.PresentedSite;
import org.assemblyengine.engine.plan.SolverInputSites;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Compares the exact context emitted by the worker after the fixture's solver observations.
class SolverCaptureConformanceTest {
  private static final Member HEIGHT = Member.optional(new Name("height"), Member.Type.INTEGER);
  private static final Member GRADE = Member.optional(Member.number(new Name("grade")));
  private static final Member MODE =
      Member.optional(Member.choice(new Name("mode"), "change", "hold", "match"));
  private static final Member RISE = Member.optional(new Name("rise"), Member.Type.INTEGER);
  private static final Member SLOPE = Member.optional(Member.number(new Name("slope")));
  private static final Member EDGE =
      Member.optional(Member.choice(new Name("edge"), "closed", "open"));

  /// The three scalar values the profile solver reads at each level.
  private record Scalars(long integer, Rational number, int choice) {}

  /// A profile's element values and first row's field values.
  private record Profile(Scalars element, Scalars row) {}

  @Test
  void aSolverReadsWrittenAndDefaultValuesFromTheCheckpointOfTheLoweringSite(@TempDir Path site)
      throws Exception {
    PresentedSite.install(site, Path.of(System.getProperty("assembly.fixtureRoot")));

    var checkpoint = WorkerListFixtures.checkpoint(site, PresentedSite.STORED);
    var capture = WorkerSolve.validate(checkpoint).orElseThrow();
    // The kind declares hold and open as the second word of each choice.
    solveProfile(
        capture,
        "unset",
        new Profile(new Scalars(3, new Rational(3, 2), 1), new Scalars(1, new Rational(5, 2), 1)));
    // The design writes change and closed, the first words, and a zero that must not fall back.
    solveProfile(
        capture,
        "written",
        new Profile(new Scalars(12, new Rational(2, 1), 0), new Scalars(0, new Rational(1, 1), 0)));
  }

  /// Invokes the solver with the actual worker problem adapted from the captured binding.
  private static void solveProfile(WorkerSolve.Capture capture, String target, Profile expected) {
    var bound =
        capture.binding().facts().elements().stream()
            .filter(element -> element.name().equals(target))
            .findFirst()
            .orElseThrow();
    var problem = WorkerSolve.problem(capture, bound).orElseThrow();
    Solver solver =
        (input, job) -> {
          var element = input.element();
          var row = element.record(new Name("rows"), 0);
          var scalars =
              new Scalars(
                  element.integerOrDefault(HEIGHT),
                  element.numberOrDefault(GRADE),
                  element.choiceOrDefault(MODE));
          var fields =
              new Scalars(
                  row.integerOrDefault(RISE),
                  row.numberOrDefault(SLOPE),
                  row.choiceOrDefault(EDGE));

          assertEquals(expected, new Profile(scalars, fields));
          assertEquals(target.equals("written"), element.has(HEIGHT.name()));
          assertEquals(target.equals("written"), row.has(RISE.name()));
          return new Stopped("profile read", List.of());
        };
    var declaration =
        new SolverDeclaration(new Name("inspect"), List.of(new Name("profile")), solver);

    assertEquals(
        new Stopped("profile read", List.of()),
        solver.solve(
            problem.forSolver(new OfferedSolver("test.profile", declaration)), new UnusedJob()));
  }

  /// A callback channel unused by the profile reader.
  private static final class UnusedJob implements Job {
    @Override
    public void progress(long done, long total) {
      throw new AssertionError("the profile reader does not report progress");
    }

    @Override
    public void progress(long done) {
      throw new AssertionError("the profile reader does not report progress");
    }

    @Override
    public boolean cancelled() {
      throw new AssertionError("the profile reader does not read cancellation");
    }
  }

  @TestFactory
  List<DynamicTest> capturesEverySolverInputQuery() throws IOException {
    return cases("solver-inputs");
  }

  @TestFactory
  List<DynamicTest> capturesEveryBiomeQuery() throws IOException {
    return cases("solver-biome");
  }

  @TestFactory
  List<DynamicTest> capturesEveryRecordedWorldRead() throws IOException {
    return cases("world-reads/recorded");
  }

  private static List<DynamicTest> cases(String directory) throws IOException {
    var path = Path.of(System.getProperty("assembly.fixtureRoot"), directory, "cases.jsonl");
    var tests =
        Files.readAllLines(path, StandardCharsets.UTF_8).stream()
            .map(SolverInputSites::parse)
            .map(row -> row.members())
            .filter(row -> !text(row.get("status")).equals("invalid"))
            .map(row -> DynamicTest.dynamicTest(text(row.get("id")), () -> capture(row)))
            .toList();
    assertFalse(tests.isEmpty());
    return tests;
  }

  /// Supplies the same bound member and snapshot that the solver queries describe.
  private static void capture(Map<String, JsonValue> row) {
    boolean biomeCase = row.containsKey("before");
    String target = biomeCase ? "current" : text(row.get("target"));
    var kinds =
        array(row.getOrDefault("kinds", new JsonArray(List.of(new JsonString("cut"))))).stream()
            .map(SolverInputSites::text)
            .map(Name::new)
            .toList();
    String kind = kinds.stream().map(Name::text).sorted().findFirst().orElseThrow();
    String expected = text(row.get("context"));
    var base = parse(expected).members();
    var corners = array(base.get("bounds"));
    var min = position(corners.getFirst());
    var max = position(corners.getLast());
    var box = new EditorResult.Box(min.x(), min.y(), min.z(), max.x(), max.y(), max.z());
    String member = text(base.get("member"));
    var bound =
        binding(
            row.getOrDefault("elements", new JsonArray(List.of())),
            target,
            kind,
            member,
            new EditorResult.SiteConstraints(box, Map.of()));
    var snapshot =
        biomeCase ? BiomeFixtureTiles.captured(row.get("before")) : world(row.get("cells"));
    var problem = problem(bound, target, snapshot);
    var inspect =
        new SolverDeclaration(
            new Name("inspect"),
            kinds,
            (_, _) -> {
              throw new AssertionError("queries are driven by the case");
            });
    problem.forSolver(new OfferedSolver("test.inputs", inspect));

    if (biomeCase && row.containsKey("kinds")) problem.otherAreas();
    for (var query : array(row.get("queries"))) observe(problem, array(query));
    assertArrayEquals(expected.getBytes(StandardCharsets.UTF_8), problem.context(new Name(member)));
  }

  /// Constructs a retained tool binding with the solver's own digest and no input data files.
  private static WorkerProblem problem(
      EditorResult.SolvedBinding bound, String target, CapturedWorld world) {
    var digest = new EditorResult.Source(new byte[32]);
    var own = Map.of(target, digest);
    var captured =
        new EditorResult.AuthoringCapture(
            Map.of(), Map.of(target, Map.of()), own, own, Optional.of(bound.constraints()));
    var components = Map.of(bound.uses().getFirst(), "sha256:" + "0".repeat(64));
    var load = new EditorResult.RegisteredLoad(components, bound.uses(), Optional.empty());
    var facts =
        new ToolBinding.Facts(
            bound.elements(),
            bound.settings(),
            Optional.of(List.of()),
            Optional.of(load),
            Optional.of(captured));
    var binding =
        new ToolBinding(
            "fixture",
            Optional.empty(),
            Map.of(),
            Map.of(),
            Optional.of(bound.metadata()),
            facts,
            true);
    var element =
        bound.elements().stream().filter(e -> e.name().equals(target)).findFirst().orElseThrow();
    return WorkerProblem.create(binding, element, world, (removed, _) -> List.copyOf(removed))
        .orElseThrow();
  }

  /// Unknown cells remain observations, even when the solver catches the refusal and continues.
  private static void observe(WorkerProblem problem, List<JsonValue> query) {
    String read = text(query.getFirst());
    if (read.equals("areas")) {
      problem.otherAreas();
      return;
    }
    var at = position(query.getLast());
    int x = Math.toIntExact(at.x());
    int y = Math.toIntExact(at.y());
    int z = Math.toIntExact(at.z());
    var world = problem.world();
    try {
      switch (read) {
        case "biome" -> world.biome(x, y, z);
        case "block" -> world.block(x, y, z);
        case "entity" -> world.hasBlockEntity(x, y, z);
        case "state" -> world.blockState(x, y, z);
        default -> throw new AssertionError("unexpected world query: " + read);
      }
    } catch (IllegalStateException unknown) {
      assertEquals(CapturedWorld.unknown(x, y, z).getMessage(), unknown.getMessage());
    }
  }
}
