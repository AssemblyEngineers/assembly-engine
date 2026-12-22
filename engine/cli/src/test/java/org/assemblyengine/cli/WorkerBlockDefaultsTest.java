package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult.SolveState;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks what a solve reads of the registry, its default states and the blocks its lowerings name,
/// through the retained worker and the planner's saved solve replay.
class WorkerBlockDefaultsTest {
  private static final Name ANSWER = new Name("answer");
  private static final String BIRCH = "minecraft:birch_log";
  private static final String AIR = "minecraft:air";
  private static final String MISSING = "example:missing";
  private static final String MALFORMED = "birch_log";
  private static final BlockState ACROSS = new BlockState(BIRCH, Map.of("axis", "x"));
  private static final JsonObject PROPERTYLESS = family(Map.of(), Map.of());
  private static final Position CORNER = new Position(0, 1, 0);
  private static final Box CELL = new Box(CORNER, CORNER);

  @TempDir Path site;

  @Test
  void workerAndPlanUseTheSameDefaultForTwoBareBirchLogs() throws Exception {
    install();
    Files.writeString(
        site.resolve("trunks.ae"),
        """
        cells trunks {
          box = { min = [0, 1, 0] max = [1, 1, 0] }
          block = "minecraft:birch_log"
        }
        """);
    var snapshot = snapshot();
    var registry = registry(log("x"), "y", false);
    var inputs = new EditorInputs(Optional.of(snapshot), Optional.of(registry));
    var checkpoint = WorkerListFixtures.checkpoint(site, inputs);
    Path selected = site.resolve(".ae/registry/" + registry.digits() + ".json");
    byte[] registryBytes = Files.readAllBytes(selected);
    Files.delete(selected);

    var problem =
        WorkerSolve.prepare(checkpoint, "track", new Name("route")).orElseThrow().problem();
    var state = problem.defaultBlockState(BIRCH).orElseThrow();
    assertEquals(ACROSS, state);
    assertThrows(UnsupportedOperationException.class, () -> state.properties().put("axis", "y"));
    assertEquals(AIR, problem.world().block(0, 1, 0));
    assertEquals(new BlockState(AIR, Map.of()), problem.world().blockState(0, 1, 0));
    save(problem.context(ANSWER));

    Files.write(selected, registryBytes);
    var outcome = new Engine(site).plan(snapshot, registry);
    if (!(outcome instanceof Outcome.Done(var plan))) throw new AssertionError(outcome);
    var written =
        new JsonObject(
            Map.of(
                "block",
                new JsonString(BIRCH),
                "properties",
                new JsonObject(Map.of("axis", new JsonString("x")))));
    assertEquals(List.of(written, written), plannedStates(plan.path()));
  }

  @Test
  void replaysOnlyConsultedDefaultsAndAbsencesWithOrWithoutASnapshot() throws Exception {
    install();
    var original = selected(registry(log("x"), "y", false));
    var problem = prepare(original);
    observe(problem);
    byte[] context = problem.context(ANSWER);

    var reordered = prepare(original);
    reordered.defaultBlockState(AIR);
    reordered.defaultBlockState(MISSING);
    reordered.defaultBlockState(BIRCH);
    reordered.defaultBlockState(BIRCH);
    assertArrayEquals(context, reordered.context(ANSWER));
    assertEquals(
        json(
            "{\"example:missing\":null,\"minecraft:air\":{},\"minecraft:birch_log\":{\"axis\":\"x\"}}"),
        ((JsonObject) json(context)).members().get("blockDefaults"));

    save(context);
    assertEquals(SolveState.CURRENT, solveState(original));
    assertEquals(SolveState.CURRENT, solveState(selected(registry(log("x"), "z", false))));
    assertEquals(SolveState.STALE, solveState(selected(registry(log("y"), "y", false))));
    assertEquals(SolveState.STALE, solveState(selected(registryWithExtraProperty())));
    assertEquals(SolveState.STALE, solveState(selected(registry(null, "y", false))));
    assertEquals(SolveState.STALE, solveState(selected(registry(log("x"), "y", true))));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));
  }

  @Test
  void malformedLookupReplaysRegistryPresenceWithoutRetainingTheId() throws Exception {
    install();
    var original = selected(registry(log("x"), "y", false));
    var problem = prepare(original);
    assertEquals(Optional.empty(), problem.defaultBlockState(MALFORMED));
    byte[] context = problem.context(ANSWER);
    save(context);

    assertEquals(SolveState.CURRENT, solveState(original));
    assertEquals(SolveState.CURRENT, solveState(selected(registry(null, "z", false))));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));
    assertEquals(JsonBoolean.TRUE, ((JsonObject) json(context)).members().get("blockDefaults"));
  }

  @Test
  void malformedLookupThatThrowsReplaysRegistryAbsence() throws Exception {
    install();
    var problem = prepare(EditorInputs.NONE);
    assertThrows(IllegalStateException.class, () -> problem.defaultBlockState(MALFORMED));
    byte[] context = problem.context(ANSWER);
    save(context);

    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.STALE, solveState(selected(registry(log("x"), "y", false))));
    assertEquals(JsonNull.NULL, ((JsonObject) json(context)).members().get("blockDefaults"));
  }

  @Test
  void caughtUnavailabilityReplaysAndLegacyContextsStayCurrent() throws Exception {
    install();
    var problem = prepare(EditorInputs.NONE);
    byte[] legacy = problem.context(ANSWER);
    assertThrows(NullPointerException.class, () -> problem.defaultBlockState(null));
    assertArrayEquals(legacy, problem.context(ANSWER));
    assertThrows(IllegalStateException.class, () -> problem.defaultBlockState(MISSING));
    save(problem.context(ANSWER));

    var knownRegistry = selected(registry(log("x"), "y", false));
    assertEquals(Optional.empty(), prepare(knownRegistry).defaultBlockState(MISSING));
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.STALE, solveState(knownRegistry));

    save(legacy);
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.CURRENT, solveState(knownRegistry));
  }

  @Test
  void loweringReplaysOnlyTheBlocksItsFormsNameEvenWhenItRefusesThem() throws Exception {
    install();
    var original = selected(registry(log("x"), "y", false));
    var problem = prepare(original);
    var cleared = new LoweredCell(new BlockState(AIR, Map.of()), Optional.empty());
    assertEquals(
        new Lowered(Map.of(CORNER, cleared), Map.of()),
        problem.lower(List.of(new Form.Clear(CELL))));
    // The component registers no such role, which refuses the forms after their blocks are read.
    assertEquals(
        new LoweringRefused(List.of("foreign_role")), problem.lower(List.of(solid(BIRCH))));
    var ground = new Form.Columns(CELL, solid(MISSING).part(), List.of());
    assertThrows(IllegalArgumentException.class, () -> problem.lower(List.of(ground)));

    byte[] context = problem.context(ANSWER);
    var birch = json("[false,{\"axis\":[\"x\",\"y\",\"z\"]},{\"axis\":\"x\"},null,[]]");
    var air = json("[false,{},{},null,[]]");
    assertEquals(
        new JsonObject(
            Map.of(
                AIR,
                new JsonString(Fingerprint.of(air).text()),
                BIRCH,
                new JsonString(Fingerprint.of(birch).text()),
                MISSING,
                JsonNull.NULL)),
        ((JsonObject) json(context)).members().get("loweredBlocks"));

    save(context);
    assertEquals(SolveState.CURRENT, solveState(original));
    assertEquals(SolveState.CURRENT, solveState(selected(registry(log("x"), "z", false))));
    assertEquals(SolveState.STALE, solveState(selected(registry(log("y"), "y", false))));
    assertEquals(SolveState.STALE, solveState(selected(registryWithExtraProperty())));
    assertEquals(SolveState.STALE, solveState(selected(registry(null, "y", false))));
    assertEquals(SolveState.STALE, solveState(selected(registry(log("x"), "y", true))));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));
  }

  @Test
  void loweringNoBlockOrWithoutARegistryReplaysTheRegistrysPresence() throws Exception {
    install();
    var known = selected(registry(log("x"), "y", false));
    var empty = prepare(known);
    byte[] unread = empty.context(ANSWER);
    assertThrows(NullPointerException.class, () -> empty.lower(null));
    assertArrayEquals(unread, empty.context(ANSWER));
    assertEquals(new Lowered(Map.of(), Map.of()), empty.lower(List.of()));
    save(empty.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(selected(registry(null, "z", false))));
    assertEquals(SolveState.STALE, solveState(EditorInputs.NONE));

    var unknown = prepare(EditorInputs.NONE);
    assertThrows(IllegalStateException.class, () -> unknown.lower(List.of(new Form.Clear(CELL))));
    save(unknown.context(ANSWER));
    assertEquals(SolveState.CURRENT, solveState(EditorInputs.NONE));
    assertEquals(SolveState.STALE, solveState(known));
  }

  private static Form.Solid solid(String block) {
    var role = new Role(new RoleName("elsewhere:body"), SpatialClass.BODY, Scope.UNSCOPED);
    return new Form.Solid(CELL, Part.of(role, "a", new BlockState(block, Map.of())));
  }

  private static void observe(WorkerProblem problem) {
    assertEquals(Optional.of(ACROSS), problem.defaultBlockState(BIRCH));
    assertEquals(Optional.empty(), problem.defaultBlockState(MISSING));
    assertEquals(Optional.of(new BlockState(AIR, Map.of())), problem.defaultBlockState(AIR));
    assertEquals(Optional.empty(), problem.defaultBlockState(MALFORMED));
    assertThrows(NullPointerException.class, () -> problem.defaultBlockState(null));
  }

  private List<JsonValue> plannedStates(String path) throws IOException {
    var cells =
        (JsonArray) json(Files.readAllBytes(site.resolve(path).resolve("cells/c.0.0.json")));
    return cells.elements().stream().map(cell -> ((JsonObject) cell).members().get("to")).toList();
  }

  private void install() throws IOException {
    TransportJobSite.install(site, WorkerListFixtures.Variant.ACCEPTANCE)
        .writeTrackSite("transport track {}\n");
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
    return new Engine(site)
        .compileForEditor(inputs, Map.of())
        .bound()
        .orElseThrow()
        .elements()
        .getFirst()
        .solved()
        .get(ANSWER.text());
  }

  private static EditorInputs selected(DigestPrefix registry) {
    return new EditorInputs(Optional.empty(), Optional.of(registry));
  }

  private DigestPrefix registryWithExtraProperty() throws IOException {
    var birch =
        family(
            Map.of("axis", new JsonString("x"), "waterlogged", new JsonString("false")),
            Map.of("axis", strings("x", "y", "z"), "waterlogged", strings("false", "true")));
    return registry(birch, "y", false);
  }

  private DigestPrefix registry(@Nullable JsonObject birch, String oakAxis, boolean registerMissing)
      throws IOException {
    var blocks = new LinkedHashMap<String, JsonValue>();
    blocks.put(AIR, PROPERTYLESS);
    blocks.put("minecraft:stone", PROPERTYLESS);
    blocks.put("minecraft:oak_log", log(oakAxis));
    if (birch != null) blocks.put(BIRCH, birch);
    if (registerMissing) blocks.put(MISSING, PROPERTYLESS);
    var registry =
        new JsonObject(
            Map.of(
                "blocks",
                new JsonObject(blocks),
                "game",
                new JsonString("test"),
                "mods",
                new JsonObject(Map.of("minecraft", new JsonString("test")))));
    return store("registry", CanonicalJson.write(registry));
  }

  private static JsonObject log(String axis) {
    return family(Map.of("axis", new JsonString(axis)), Map.of("axis", strings("x", "y", "z")));
  }

  private static JsonObject family(
      Map<String, JsonValue> defaults, Map<String, JsonValue> properties) {
    return new JsonObject(
        Map.of(
            "mod", new JsonString("minecraft"),
            "states",
                new JsonObject(
                    Map.of(
                        "default",
                        new JsonObject(defaults),
                        "properties",
                        new JsonObject(properties))),
            "traits", new JsonObject(Map.of("block_entity", JsonBoolean.FALSE))));
  }

  private static JsonArray strings(String... values) {
    return new JsonArray(List.of(values).stream().<JsonValue>map(JsonString::new).toList());
  }

  private DigestPrefix snapshot() throws IOException {
    // One stone floor supports the authored cells in the air above it.
    String snapshot =
        """
        {"box":{"count_x":1,"count_z":1,"cx":0,"cz":0},"chunks":[{"chunk":[0,0],"palette":[{"block":"minecraft:stone","properties":{}},{"block":"minecraft:air","properties":{}}],"runs":[0,256,1,3840],"status":"ok"}],"dimension":"minecraft:overworld","height":16,"min_y":0,"tick":0}
        """;
    return store("snapshots", snapshot.strip().getBytes(StandardCharsets.UTF_8));
  }

  private DigestPrefix store(String directory, byte[] bytes) throws IOException {
    String digest = Fingerprint.of(bytes).digits();
    Path folder = Files.createDirectories(site.resolve(".ae").resolve(directory));
    Files.write(folder.resolve(digest + ".json"), bytes);
    return new DigestPrefix(digest);
  }

  private static JsonValue json(String text) {
    return json(text.getBytes(StandardCharsets.UTF_8));
  }

  private static JsonValue json(byte[] bytes) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(bytes)).value();
  }
}
