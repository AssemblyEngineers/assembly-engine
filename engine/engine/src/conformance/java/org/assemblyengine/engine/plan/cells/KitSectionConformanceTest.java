package org.assemblyengine.engine.plan.cells;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.DesignRecipe;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.KitSection;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.registry.DeclaredFamilies;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.ChunkStatus;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Holds the shown section of a kit to the kit grid fixtures, each with the registry dump and the
/// families of its case, and to what a plan writes where a compiled path sweeps the same section.
class KitSectionConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1");

  // Fences, walls, a wall on a wall and one under a fence, a stair, a brace and leaves at four
  // distances from a log.
  private static final String SWEPT =
      """
      kit cross {
        version = 1
        roles = {
          wall = "minecraft:stone_brick_wall"
          fence = "minecraft:oak_fence"
          core = "minecraft:stone"
          step = "minecraft:stone_brick_stairs[facing=south]"
          trunk = "minecraft:oak_log"
          leaf = "minecraft:oak_leaves"
        }
        legend = { w = wall f = fence c = core s = step o = trunk l = leaf b = chord }
      }

      brace chord {
        flat = "minecraft:stone_brick_wall"
        gentle = "minecraft:stone"
        diagonal = "minecraft:stone"
        steep = "minecraft:stone"
      }

      section cross {
        bay = 1
        at = [1, 1]
        rows = [
          "w...f.",
          "wwfcwl",
          "sbolll"
        ]
      }
      """;

  // One part of the sweep for each run of one paint down a column of the grid above.
  private static final String SWEEP =
      """
      wall eastward {
        kit = "kits/cross.aekit"
        from = { min = [1, 64, 4] max = [1, 64, 4] }
        to = { min = [13, 64, 4] max = [13, 64, 4] }
        runs = 12
      }
      """;

  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 60, 0]
          max = [15, 70, 15]
        }
        uses = ["fixture.kits"]
      }
      """;

  @TempDir Path site;

  @TestFactory
  Stream<DynamicTest> everySectionCaseIsShownAsItSays() throws IOException {
    List<Path> directories;
    try (Stream<Path> list = Files.list(FIXTURES.resolve("kit-grids"))) {
      directories =
          list.filter(directory -> Files.exists(directory.resolve("section.json")))
              .sorted()
              .toList();
    }
    assertFalse(directories.isEmpty(), "the fixtures have section cases");

    return directories.stream()
        .map(directory ->
            DynamicTest.dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path directory) throws IOException {
    var params = (JsonObject) json(directory.resolve("section.json"));
    // Params of another form are the request's to refuse.
    if (!(params.members().get("section") instanceof JsonString name)) return;

    String text = Files.readString(directory.resolve("kit.aekit"), StandardCharsets.UTF_8);
    KitSection shown =
        Files.exists(directory.resolve("registry.json"))
            ? Engine.kitSection(text, name.value(), recipe(directory))
            : Engine.kitSection(text, name.value());

    switch (shown) {
      case KitSection.Shown rows -> assertEquals(json(directory.resolve("rows.json")), rows.rows());
      case KitSection.UnreadableKit _ ->
          assertEquals("Unreadable kit", member(directory.resolve("error.json"), "message"));
      case KitSection.UnknownSection unknown -> {
        var error = (JsonObject) json(directory.resolve("error.json"));
        var data = (JsonObject) error.members().get("data");
        assertEquals(new JsonString(unknown.section()), data.members().get("section"));
      }
    }
  }

  @Test
  void aCompiledStraightPathHoldsTheShownStatesAwayFromItsEnds() throws Exception {
    writeSite();
    var engine = new Engine(site);
    var snapshot = StoredNames.selector(site.resolve(".ae/snapshots"));
    var registry = StoredNames.selector(site.resolve(".ae/registry"));

    var compiled =
        engine.compileForEditor(
            new EditorInputs(Optional.of(snapshot), Optional.of(registry)), Map.of());
    DesignRecipe recipe =
        compiled
            .bound()
            .flatMap(bound -> bound.recipe())
            .orElseThrow(() -> new AssertionError("no design: " + compiled.findings()));
    var shown = assertInstanceOf(KitSection.Shown.class, Engine.kitSection(SWEPT, "cross", recipe));

    Outcome<Planned> outcome = engine.plan(snapshot, registry);
    var planned =
        assertInstanceOf(
            Planned.class,
            assertInstanceOf(Outcome.Done.class, outcome, outcome.toString()).value());
    Map<List<Long>, JsonValue> cells = cells(site.resolve(planned.path()).resolve("cells"));

    List<JsonValue> rows = shown.rows().elements();
    for (long x = 3; x <= 11; x++) {
      for (int row = 0; row < rows.size(); row++) {
        List<JsonValue> columns = ((JsonArray) rows.get(row)).elements();
        for (int column = 0; column < columns.size(); column++) {
          // The cell on the path is in column 1 of row 1, and the path runs east at y 64 and z 4.
          var at = List.of(x, 65L - row, 3L + column);
          assertEquals(
              columns.get(column),
              cells.getOrDefault(at, JsonNull.NULL),
              "row " + row + " column " + column + " at x " + x);
        }
      }
    }
    // The comparison would hold of a section nothing is predicted in, so name one prediction.
    var leaf = (JsonObject) ((JsonArray) rows.get(1)).elements().get(5);
    assertEquals(
        new JsonString("4"),
        ((JsonObject) leaf.members().get("properties")).members().get("distance"));
  }

  /// A site of the kit fixtures' components and the vanilla pack, over a snapshot of air.
  private void writeSite() throws IOException {
    Path headings = FIXTURES.resolve("lowering/kit-headings/site");
    var lock = (JsonObject) json(headings.resolve("ae.lock"));
    var locked = (JsonObject) lock.members().get("components");
    // Only the sweeping component: the lock's other one declares families the vanilla pack does.
    var components = new LinkedHashMap<String, JsonValue>();
    components.put("fixture.kits", locked.members().get("fixture.kits"));
    try (Stream<Path> jars = Files.list(headings.resolve(".ae/components"))) {
      for (Path jar : jars.sorted().toList()) {
        write(".ae/components/" + jar.getFileName(), Files.readAllBytes(jar));
      }
    }
    byte[] vanilla = Files.readAllBytes(VANILLA.resolve("vanilla-1.20.1.jar"));
    write(".ae/components/" + Fingerprint.of(vanilla).digits() + ".jar", vanilla);
    components.put("vanilla_1_20_1", new JsonString(Fingerprint.of(vanilla).text()));
    write(
        "ae.lock",
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));

    write("site.ae", SITE.getBytes(StandardCharsets.UTF_8));
    write("sweep.ae", SWEEP.getBytes(StandardCharsets.UTF_8));
    write("data/kits/cross.aekit", SWEPT.getBytes(StandardCharsets.UTF_8));
    stored(".ae/snapshots", air());
    stored(".ae/registry", CanonicalJson.write(json(VANILLA.resolve("registry-1.20.1.json"))));
  }

  /// A snapshot of one chunk of air, as a fetch stores it.
  private static byte[] air() {
    String text =
        "{\"box\":{\"count_x\":1,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[{\"chunk\":[0,0],"
            + "\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}}],\"runs\":[0,98304],"
            + "\"status\":\"ok\"}],\"dimension\":\"minecraft:overworld\",\"height\":384,"
            + "\"min_y\":-64,\"tick\":0}";

    return text.getBytes(StandardCharsets.UTF_8);
  }

  private void stored(String directory, byte[] bytes) throws IOException {
    write(directory + "/" + Fingerprint.of(bytes).digits() + ".json", bytes);
  }

  private void write(String path, byte[] bytes) throws IOException {
    Path file = site.resolve(path);
    Files.createDirectories(file.getParent());
    Files.write(file, bytes);
  }

  /// What each cell of a plan is written to, by position.
  private static Map<List<Long>, JsonValue> cells(Path directory) throws IOException {
    var cells = new HashMap<List<Long>, JsonValue>();
    try (Stream<Path> files = Files.list(directory)) {
      for (Path file : files.sorted().toList()) {
        for (JsonValue value : ((JsonArray) json(file)).elements()) {
          var cell = (JsonObject) value;
          List<Long> at =
              ((JsonArray) cell.members().get("at"))
                  .elements().stream().map(axis -> Long.parseLong(text(axis))).toList();
          cells.put(at, cell.members().get("to"));
        }
      }
    }

    return cells;
  }

  /// A recipe of no element, which holds only what a prediction reads.
  private static DesignRecipe recipe(Path directory) throws IOException {
    var chunk = new SnapshotChunk.Missing(new ChunkPos(0, 0), ChunkStatus.UNGENERATED);
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 0, 0, 16, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
    var registry =
        assertInstanceOf(
            Parsed.Accepted.class,
            Registry.read(CanonicalJson.write(json(directory.resolve("registry.json")))));
    FamilyDeclarations families = DeclaredFamilies.read(directory.resolve("families.json"));

    return new RecipeData(
        List.of(),
        List.of(),
        new TreeMap<>(),
        List.of(),
        List.of(),
        Set.of(),
        snapshot,
        (Registry) registry.value(),
        families);
  }

  private static String member(Path file, String name) throws IOException {
    return ((JsonString) ((JsonObject) json(file)).members().get(name)).value();
  }

  private static String text(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  private static JsonValue json(Path file) throws IOException {
    ReadResult read = CanonicalJson.readValue(Files.readAllBytes(file));
    return assertInstanceOf(ReadResult.Accepted.class, read, file + ": " + read).value();
  }
}
