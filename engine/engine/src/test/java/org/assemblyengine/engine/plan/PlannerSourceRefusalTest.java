package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.SharedFindingExamples;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.cells.ClaimDesign;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.SolvedData;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.engine.store.SnapshotCache;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks the editor evidence retained when binding succeeds but form validation refuses a plan.
class PlannerSourceRefusalTest {
  private static final String COMPONENT = "fixture.routes";
  private static final String ROUTE = "route";
  private static final String FIRST = "first";
  private static final String SECOND = "second";
  private static final String SITE_DESIGN =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, 0, 0] max = [1, 1, 1] }
        uses = ["fixture.routes"]
      }
      """;
  private static final String OUTSIDE_CELLS =
      """
      cells floor {
        box = { min = [-1, 0, 0] max = [0, 0, 0] }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path site;

  @Test
  void aFormRefusalKeepsMemberFactsFromTheBindingBeforeLowering() throws Exception {
    var compiling = compiling();
    Files.writeString(site.resolve("site.ae"), SITE_DESIGN);
    Files.writeString(site.resolve("route.ae"), "route route {}\n");
    Path solves = Files.createDirectories(site.resolve("data/solved"));
    Files.write(solves.resolve("route.first"), new byte[] {1});
    Files.write(solves.resolve("route.second"), currentSolve());
    var data = SiteDirectory.captureData(site, List.of());
    var designs =
        SiteDirectory.captureWithDisk(
            site, List.of(), Map.of("floor.ae", OUTSIDE_CELLS.getBytes(StandardCharsets.UTF_8)));

    var planner = new Planner(site, Fingerprint.of(new byte[0]).text());
    var result = planner.compile(compiling, designs, data);

    assertEquals(
        new Outcome.Refused<>(
            List.of(
                new Finding.Plain(
                    Code.OUTSIDE_BOUNDS,
                    Cause.OUTSIDE_BOUNDS,
                    new Place.Position("floor.ae", 2, 3)))),
        result.outcome());
    assertEquals(
        Map.of(ROUTE, Map.of(FIRST, SolveState.INVALID, SECOND, SolveState.CURRENT)),
        result.solved());
    assertTrue(result.lowered().isEmpty());
    assertTrue(result.design().isEmpty());
    assertFalse(Files.exists(site.resolve(".ae/plans")));
    assertFalse(Files.exists(site.resolve(".ae/protections.json")));
  }

  /// A missing member reaches the lowerer. A stale binding must stop it before that call.
  @Test
  void aForeignDesignRequiresFreshSolutionsWithoutRunningASolver() throws IOException {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var compiling =
        compiling(
            new Lowers.Forms(_ -> {
              calls.incrementAndGet();
              throw new LoweringRefusal("missing_solution");
            }));
    Files.writeString(
        site.resolve("world.ae"),
        "world hall { format = 2 language = 1 uses = [\"fixture.routes\"] }");
    Files.createDirectories(site.resolve(".ae-world"));
    Files.writeString(
        site.resolve(".ae-world/format.json"),
        "{\"features\":[\"shared_claims\"],\"format\":2,\"world\":\"hall\"}");
    Files.createDirectories(site.resolve("blue/data/solved"));
    Files.writeString(
        site.resolve("blue/assembly.ae"),
        "assembly blue { dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    var view = OpenedWorld.readAssembly(site, "blue");
    var planner = new Planner(view, "test", new ComponentRegistry.Session(), new SnapshotCache());
    var design = site.resolve("blue/route.ae");
    Files.writeString(design, "route blue.route {}");
    var missing =
        assertThrows(ClaimDesign.Refusal.class, () -> planner.readClaimDesign(view, compiling));
    assertEquals(
        "AE4403 blue needs a current solution. Solve blue.route.first. Run ae solve --assembly blue --stale.",
        missing.getMessage());
    SharedFindingExamples.check("AE4403", Files.readString(design));
    assertEquals(1, calls.get());
    Files.write(site.resolve("blue/data/solved/route.second"), currentSolve());
    var stale =
        assertThrows(ClaimDesign.Refusal.class, () -> planner.readClaimDesign(view, compiling));
    assertEquals(
        "AE4403 blue needs a current solution. Solve blue.route.second. Run ae solve --assembly blue --stale.",
        stale.getMessage());
    assertEquals(1, calls.get());
  }

  /// Uses a stored snapshot and registry while isolating the lowerer from fixture components.
  private Planner.Compiling compiling() throws IOException {
    return compiling(new Lowers.Forms(_ -> fail("lowering must not run after a source refusal")));
  }

  /// Supply the same declarations to a foreign design and the ordinary editor check.
  private Planner.Compiling compiling(Lowers.Forms lowerer) throws IOException {
    var snapshot = new DigestPrefix("bda5");
    var registry = new DigestPrefix("9e13");
    copyStoredFiles("snapshots");
    copyStoredFiles("registry");
    var stored =
        ((Outcome.Done<StoredInputs.Loaded>)
                StoredInputs.load(new SnapshotStore(site), snapshot, registry))
            .value();
    var registration =
        new Registration(
            ROUTE,
            COMPONENT,
            List.of(
                Member.solvedDataFile(new Name(FIRST)), Member.solvedDataFile(new Name(SECOND))),
            List.of(),
            List.of(),
            lowerer,
            new TreeMap<>());
    var components =
        new Loaded(
            List.of(registration),
            List.of(COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());
    return new Planner.Compiling(
        snapshot,
        stored,
        components,
        OptionalInt.empty(),
        Map.of(),
        Planner.CompileMode.EDITOR,
        List.of());
  }

  /// Uses the same stored bytes as the planner's lowering fixtures.
  private void copyStoredFiles(String kind) throws IOException {
    Path source =
        Path.of(System.getProperty("assembly.fixtureRoot"), "lowering/base/site/.ae", kind);
    Path destination = Files.createDirectories(site.resolve(".ae").resolve(kind));
    try (var files = Files.list(source)) {
      for (Path file : files.toList()) {
        Files.copy(file, destination.resolve(file.getFileName()));
      }
    }
  }

  private static byte[] currentSolve() {
    String context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"second\",\"protections\":[]}";
    return SolvedData.write(context.getBytes(StandardCharsets.UTF_8), new byte[0]);
  }
}
