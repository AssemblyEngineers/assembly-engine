package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises the captured worker and the planner's replay of its saved query.
class WorkerReplacementPhysicsTest {
  private static final Name ANSWER = new Name("answer");
  private static final Position TRUNK = new Position(0, 1, 0);
  private static final Position LEAF = new Position(1, 1, 0);
  private static final Position UNKNOWN = new Position(16, 1, 0);
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState LOG = new BlockState("minecraft:oak_log", Map.of("axis", "x"));
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  // The first two cells of the floor are stone, and hold a trunk and a leaf respectively.
  private static final String BASE_RUNS = "0,2,1,254,2,1,3,1,1,3838";
  // One unrelated stone appears in the last column of the second layer.
  private static final String DISTANT_RUNS = "0,2,1,254,2,1,3,1,1,253,0,1,1,3584";
  // An unsupported falling cell is placed beside the trunk on the second layer.
  private static final String FALLING_RUNS = "0,2,1,254,2,1,3,1,1,14,4,1,1,3823";

  @TempDir Path site;

  @Test
  void replacementQueriesRecordEmptyResultsAndReplayOnlyTheCheckedEdit() throws Exception {
    install();
    var original = snapshot(BASE_RUNS);
    var distant = snapshot(DISTANT_RUNS);
    var falling = snapshot(FALLING_RUNS);
    var problem = prepare(original);
    byte[] legacy = problem.context(ANSWER);

    assertEquals(List.of(), problem.stranded(List.of(TRUNK, TRUNK), Map.of(TRUNK, LOG)));
    byte[] context = problem.context(ANSWER);

    var equivalent = prepare(original);
    assertEquals(List.of(), equivalent.stranded(List.of(), Map.of(TRUNK, LOG)));
    assertArrayEquals(context, equivalent.context(ANSWER));

    save(context);
    assertEquals(SolveState.CURRENT, solveState(original));
    assertEquals(SolveState.CURRENT, solveState(distant));
    assertEquals(SolveState.STALE, solveState(falling));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));

    save(legacy);
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
  }

  @Test
  void removalOverloadsSaveTheSameNormalizedEditAndReplayItsResult() throws Exception {
    install();
    var original = snapshot(BASE_RUNS);
    var harmless = new Position(8, 2, 8);
    var problem = prepare(original);
    assertEquals(List.of(LEAF), problem.stranded(List.of(harmless, TRUNK, TRUNK)));
    byte[] context = problem.context(ANSWER);

    var equivalent = prepare(original);
    assertEquals(List.of(LEAF), equivalent.stranded(List.of(TRUNK, harmless), Map.of()));
    assertArrayEquals(context, equivalent.context(ANSWER));
    assertEquals(List.of(LEAF), equivalent.stranded(List.of(harmless, TRUNK)));
    assertArrayEquals(context, equivalent.context(ANSWER));

    save(context);
    assertEquals(SolveState.CURRENT, solveState(original));
    assertEquals(SolveState.CURRENT, solveState(snapshot(DISTANT_RUNS)));
    assertEquals(SolveState.STALE, solveState(snapshot(FALLING_RUNS)));
  }

  @Test
  void emptyRemovalChecksDistinguishAnEmptyResultFromAnAbsentSnapshot() throws Exception {
    install();
    var original = snapshot(BASE_RUNS);
    var captured = prepare(original);
    assertEquals(List.of(), captured.stranded(List.of()));
    save(captured.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(snapshot(FALLING_RUNS)));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));

    var absent = prepare(EditorInputs.NONE);
    assertEquals(
        "No stored snapshot",
        assertThrows(IllegalStateException.class, () -> absent.stranded(List.of(), Map.of()))
            .getMessage());
    save(absent.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.STALE, solveState(original));
  }

  @Test
  void removalRefusalsReplayTheFirstUnknownCellInFootprintOrder() throws Exception {
    install();
    var original = snapshot(BASE_RUNS);
    var captured = prepare(original);
    var later = new Position(-1, 2, 0);
    assertEquals(
        "Unknown cell at 16,1,0",
        assertThrows(IllegalStateException.class, () -> captured.stranded(List.of(later, UNKNOWN)))
            .getMessage());
    save(captured.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(snapshot(DISTANT_RUNS)));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));
  }

  @Test
  void theWorkerReportsLossAndRefusesInvalidAndUnavailableReplacements() throws Exception {
    install();
    var original = snapshot(BASE_RUNS);
    Problem captured = prepare(original);
    assertEquals(List.of(LEAF), captured.stranded(List.of(), Map.of(TRUNK, STONE)));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            captured.stranded(
                List.of(), Map.of(TRUNK, new BlockState("minecraft:oak_log", Map.of()))));
    assertEquals(
        "Unknown cell at 16,1,0",
        assertThrows(
                IllegalStateException.class,
                () -> captured.stranded(List.of(), Map.of(UNKNOWN, STONE)))
            .getMessage());

    var absent = prepare(EditorInputs.NONE);
    assertEquals(
        "No stored snapshot",
        assertThrows(
                IllegalStateException.class, () -> absent.stranded(List.of(), Map.of(TRUNK, LOG)))
            .getMessage());
    save(absent.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.STALE, solveState(original));
  }

  private void save(byte[] context) throws IOException {
    Path answer = Files.createDirectories(site.resolve("data/solved")).resolve("track.answer");
    Files.write(answer, Engine.solvedEnvelope(context, new byte[] {1, 2, 3}));
  }

  private WorkerProblem prepare(EditorInputs inputs) throws Exception {
    var checkpoint = WorkerListFixtures.checkpoint(site, inputs);
    return WorkerSolve.prepare(checkpoint, "track", new Name("route")).orElseThrow().problem();
  }

  private SolveState solveState(EditorInputs inputs) throws Exception {
    var result = new Engine(site).compileForEditor(inputs, Map.of());
    return result.bound().orElseThrow().elements().stream()
        .filter(element -> element.name().equals("track"))
        .findFirst()
        .orElseThrow()
        .solved()
        .get(ANSWER.text());
  }

  private void install() throws IOException {
    var transport = TransportJobSite.install(site, WorkerListFixtures.Variant.ACCEPTANCE);
    var mapping = new TreeMap<>(transport.components());
    mapping.put("fixture.physics", WorkerListFixtures.installPhysics(site));
    TransportJobSite.writeLock(site, mapping);
    transport.writeTrackSite("transport track {}\n");
    Path directory = Files.createDirectories(site.resolve(".ae/registry"));
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json"),
        directory.resolve(REGISTRY + ".json"));
  }

  private EditorInputs snapshot(String runs) throws IOException {
    String document =
        """
        {"box":{"count_x":1,"count_z":1,"cx":0,"cz":0},"chunks":[{"chunk":[0,0],"palette":[{"block":"minecraft:stone","properties":{}},{"block":"minecraft:air","properties":{}},{"block":"minecraft:oak_log","properties":{"axis":"y"}},{"block":"minecraft:oak_leaves","properties":{"distance":"1","persistent":"false","waterlogged":"false"}},{"block":"minecraft:sand","properties":{}}],"runs":[RUNS],"status":"ok"}],"dimension":"minecraft:overworld","height":16,"min_y":0,"tick":0}
        """
            .strip()
            .replace("RUNS", runs);
    if (!runs.equals(FALLING_RUNS)) {
      document = document.replace(",{\"block\":\"minecraft:sand\",\"properties\":{}}", "");
    }
    byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
    String digest = Fingerprint.of(bytes).digits();
    Path directory = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.write(directory.resolve(digest + ".json"), bytes);
    return new EditorInputs(
        Optional.of(new DigestPrefix(digest)), Optional.of(new DigestPrefix(REGISTRY)));
  }
}
