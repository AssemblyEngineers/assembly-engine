package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CanonicalStream.Token;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.solve.CapturedSolverInputs;
import org.assemblyengine.engine.solve.CapturedWorld.State;
import org.assemblyengine.engine.solve.StrandedQueries;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the world cases against the operation reconstructed from retained inputs.
class StrandedConformanceTest {
  private static final long BOX_MINIMUM_COORDINATE = 0;
  private static final long BOX_MAXIMUM_COORDINATE = 1;
  private static final int BOX_X_MINIMUM_FIELD = 1;
  private static final int BOX_Y_MINIMUM_FIELD = 2;
  private static final int BOX_Z_MINIMUM_FIELD = 3;
  private static final int BOX_X_MAXIMUM_FIELD = 4;
  private static final int BOX_Y_MAXIMUM_FIELD = 5;
  private static final int BOX_Z_MAXIMUM_FIELD = 6;
  private static final int CELL_X_FIELD = 1;
  private static final int CELL_Y_FIELD = 2;
  private static final int CELL_Z_FIELD = 3;
  private static final int BLOCK_ROLE_FIELD = 4;
  private static final int FLOOR_FIELD = 1;
  private static final int CHUNK_SIZE = 16;
  private static final int FIRST_RUN_LENGTH = 1;
  private static final int SNAPSHOT_MINIMUM_Y = 0;
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "stranded");
  private static final Set<String> START_CASES = Set.of("incomplete-capture", "missing-pack");
  private static final String PACK =
      "e436fce9f7367b99e80f99dc28b8d05f73cb168e8dd61b589f87bad4779d959d";
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final Content AIR = new Content.Plain("minecraft:air", Map.of());

  /// Inclusive known coverage of one retained tile.
  private record Box(long x, long y, long z, long maxX, long maxY, long maxZ) {}

  /// Inputs and expected outcome of a fixture world.
  private record Case(
      List<Box> boxes,
      long floor,
      Map<Position, Content> cells,
      List<CapturedSolverInputs.Cell> removed,
      Map<CapturedSolverInputs.Cell, State> replacements,
      List<CapturedSolverInputs.Cell> expected,
      boolean absent,
      boolean nullList,
      boolean nullElement,
      String error) {}

  @TestFactory
  Stream<DynamicTest> everyWorldCase() throws IOException {
    List<Path> cases;
    try (var entries = Files.list(FIXTURES)) {
      cases = entries.filter(Files::isDirectory).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "stranded fixtures are missing");
    assertTrue(
        cases.stream()
            .map(path -> path.getFileName().toString())
            .toList()
            .containsAll(START_CASES));
    return cases.stream()
        .filter(path -> !START_CASES.contains(path.getFileName().toString()))
        .map(path -> dynamicTest(path.getFileName().toString(), () -> run(read(path))));
  }

  private static void run(Case fixture) throws Exception {
    var world = fixture.absent() ? new EditorResult.WorldSelection.Absent() : selected(fixture);
    var constraints =
        new EditorResult.SiteConstraints(
            new EditorResult.Box(
                BOX_MINIMUM_COORDINATE,
                BOX_MINIMUM_COORDINATE,
                BOX_MINIMUM_COORDINATE,
                BOX_MAXIMUM_COORDINATE,
                BOX_MAXIMUM_COORDINATE,
                BOX_MAXIMUM_COORDINATE),
            Map.of(),
            Optional.of(world),
            Optional.of(
                new EditorResult.RegistrySelection.Selected(
                    "registry", new EditorResult.Source(registry()))));
    var inputs =
        Engine.capturedSolverInputs(
                load(), new EditorResult.Metadata(List.of(), Map.of(), List.of()), constraints)
            .orElseThrow();
    List<CapturedSolverInputs.Cell> values = new ArrayList<>(fixture.removed());
    if (fixture.nullElement()) {
      CapturedSolverInputs.Cell nullCell = null;
      values.add(nullCell);
    }
    List<CapturedSolverInputs.Cell> removed = fixture.nullList() ? null : values;
    checkAndReplay(fixture, inputs, removed);
  }

  /// The captured outcome must match the fixture and replay through the world's physical check.
  private static void checkAndReplay(
      Case fixture, CapturedSolverInputs inputs, List<CapturedSolverInputs.Cell> removed)
      throws Exception {
    var queries = new StrandedQueries();
    var check = inputs.physicalCheck();
    if ("NullPointerException".equals(fixture.error())) {
      assertThrows(
          NullPointerException.class,
          () -> queries.observe(check, removed, fixture.replacements()));
      assertTrue(queries.observation().isEmpty());
      return;
    }
    if (fixture.error() != null) {
      var error =
          assertThrows(
              IllegalStateException.class,
              () -> queries.observe(check, removed, fixture.replacements()));
      assertEquals(fixture.error(), error.getMessage());
    } else {
      assertEquals(fixture.expected(), queries.observe(check, removed, fixture.replacements()));
    }

    var recorded = CanonicalJson.stream(CanonicalJson.write(queries.observation().orElseThrow()));
    assertEquals(Token.START_ARRAY, recorded.next());
    var replay = StrandedQueries.read(recorded);
    assertEquals(Token.END, recorded.next());
    assertTrue(replay.test(inputs.world().physicalCheck().orElseThrow()));
  }

  private static Case read(Path directory) throws IOException {
    var boxes = new ArrayList<Box>();
    var cells = new LinkedHashMap<Position, Content>();
    var removed = new ArrayList<CapturedSolverInputs.Cell>();
    var replacements = new LinkedHashMap<CapturedSolverInputs.Cell, State>();
    var expected = new ArrayList<CapturedSolverInputs.Cell>();
    long floor = 0;
    boolean absent = false, nullList = false, nullElement = false;
    String error = null;
    for (String line : Files.readAllLines(directory.resolve("case.txt"))) {
      if (line.isBlank() || line.startsWith("#")) continue;
      String[] fields = line.split(" ");
      switch (fields[0]) {
        case "box" ->
            boxes.add(
                new Box(
                    number(fields, BOX_X_MINIMUM_FIELD),
                    number(fields, BOX_Y_MINIMUM_FIELD),
                    number(fields, BOX_Z_MINIMUM_FIELD),
                    number(fields, BOX_X_MAXIMUM_FIELD),
                    number(fields, BOX_Y_MAXIMUM_FIELD),
                    number(fields, BOX_Z_MAXIMUM_FIELD)));
        case "floor" -> floor = number(fields, FLOOR_FIELD);
        case "cell" -> cells.put(position(fields), content(fields[BLOCK_ROLE_FIELD]));
        case "remove" -> removed.add(cell(fields));
        case "replace" -> {
          var state = content(fields[BLOCK_ROLE_FIELD]);
          replacements.put(cell(fields), new State(state.block(), state.properties()));
        }
        case "expect" -> expected.add(cell(fields));
        case "absent" -> absent = true;
        case "null-list" -> nullList = true;
        case "null-element" -> nullElement = true;
        case "error" -> error = line.substring("error ".length());
        default -> throw new IllegalArgumentException("unknown fixture line: " + line);
      }
    }
    return new Case(
        boxes, floor, cells, removed, replacements, expected, absent, nullList, nullElement, error);
  }

  private static long number(String[] fields, int index) {
    return Long.parseLong(fields[index]);
  }

  private static Position position(String[] fields) {
    return new Position(
        number(fields, CELL_X_FIELD), number(fields, CELL_Y_FIELD), number(fields, CELL_Z_FIELD));
  }

  private static CapturedSolverInputs.Cell cell(String[] fields) {
    return new CapturedSolverInputs.Cell(
        number(fields, CELL_X_FIELD), number(fields, CELL_Y_FIELD), number(fields, CELL_Z_FIELD));
  }

  private static Content content(String role) {
    return switch (role) {
      case "stone" -> new Content.Plain("minecraft:stone", Map.of());
      case "falls" -> new Content.Plain("minecraft:sand", Map.of());
      case "log" -> new Content.Plain("minecraft:oak_log", Map.of());
      case "crosswise-log" -> new Content.Plain("minecraft:oak_log", Map.of("axis", "x"));
      case "leaf" -> new Content.Plain("minecraft:oak_leaves", Map.of("persistent", "false"));
      case "kept" -> new Content.Plain("minecraft:oak_leaves", Map.of("persistent", "true"));
      case "free" -> new Content.Plain("fixture:free", Map.of());
      default -> throw new IllegalArgumentException("unknown role: " + role);
    };
  }

  private static EditorResult.WorldSelection.Selected selected(Case fixture) {
    var files = new LinkedHashMap<String, EditorResult.Source>();
    var tiles = new ArrayList<String>();
    for (Box box : fixture.boxes()) {
      Snapshot snapshot = snapshot(box, fixture);
      byte[] bytes = snapshot.toBytes();
      String digest = StoreReader.digest(bytes);
      files.put(".ae/snapshots/" + digest + ".json", new EditorResult.Source(bytes));
      Snapshot.Area area = snapshot.box();
      tiles.add(
          "{\"box\":{\"count_x\":"
              + area.countX()
              + ",\"count_z\":"
              + area.countZ()
              + ",\"cx\":"
              + area.cx()
              + ",\"cz\":"
              + area.cz()
              + "},\"digest\":\""
              + digest
              + "\"}");
    }
    assertFalse(files.isEmpty());
    if (tiles.size() == 1)
      return new EditorResult.WorldSelection.Selected(files.keySet().iterator().next(), files);
    Box first = fixture.boxes().getFirst();
    long height = first.maxY() - first.y() + 1;
    String manifest =
        "{\"dimension\":\"minecraft:overworld\",\"height\":"
            + height
            + ",\"min_y\":"
            + fixture.floor()
            + ",\"tick\":0,\"tiles\":["
            + String.join(",", tiles)
            + "]}";
    byte[] bytes = manifest.getBytes(StandardCharsets.UTF_8);
    String path = ".ae/manifests/" + StoreReader.digest(bytes) + ".json";
    files.put(path, new EditorResult.Source(bytes));
    return new EditorResult.WorldSelection.Selected(path, files);
  }

  private static Snapshot snapshot(Box box, Case fixture) {
    int cx = Math.toIntExact(Math.floorDiv(box.x(), CHUNK_SIZE));
    int cz = Math.toIntExact(Math.floorDiv(box.z(), CHUNK_SIZE));
    int countX = Math.toIntExact(Math.floorDiv(box.maxX(), CHUNK_SIZE) - cx + 1);
    int countZ = Math.toIntExact(Math.floorDiv(box.maxZ(), CHUNK_SIZE) - cz + 1);
    long height = box.maxY() - box.y() + 1;
    var chunks = new ArrayList<SnapshotChunk>();
    for (int z = cz; z < cz + countZ; z++) {
      for (int x = cx; x < cx + countX; x++) {
        var palette = new ArrayList<Content>();
        var indices = new ArrayList<Integer>();
        for (long dy = 0; dy < height; dy++) {
          for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
              Content value =
                  fixture
                      .cells()
                      .getOrDefault(
                          new Position((long) x * 16 + dx, box.y() + dy, (long) z * 16 + dz), AIR);
              int index = palette.indexOf(value);
              if (index < 0) {
                index = palette.size();
                palette.add(value);
              }
              indices.add(index);
            }
          }
        }
        var runs = new ArrayList<SnapshotChunk.Run>();
        for (int index : indices) {
          if (!runs.isEmpty() && runs.getLast().paletteIndex() == index) {
            var previous = runs.removeLast();
            runs.add(new SnapshotChunk.Run(index, previous.count() + 1));
          } else runs.add(new SnapshotChunk.Run(index, FIRST_RUN_LENGTH));
        }
        chunks.add(new SnapshotChunk.Ok(new ChunkPos(x, z), palette, runs));
      }
    }
    return new Snapshot(
        "minecraft:overworld",
        SNAPSHOT_MINIMUM_Y,
        fixture.floor(),
        height,
        new Snapshot.Area(cx, cz, countX, countZ),
        chunks);
  }

  private static byte[] registry() throws IOException {
    Path path =
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json");
    String original = Files.readString(path);
    String free =
        "\"fixture:free\":{\"mod\":\"fixture\",\"states\":{\"default\":{},\"properties\":{}},\"traits\":{\"block_entity\":false,\"replaceable\":true}},";
    return original
        .replace("{\"blocks\":{", "{\"blocks\":{" + free)
        .getBytes(StandardCharsets.UTF_8);
  }

  private static EditorResult.RegisteredLoad load() throws IOException {
    Path path =
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "block-packs",
            "physics",
            ".ae",
            "components",
            PACK + ".jar");
    var result = new ByteArrayOutputStream();
    try (var input = new ZipInputStream(new ByteArrayInputStream(Files.readAllBytes(path)));
        var output = new ZipOutputStream(result)) {
      for (ZipEntry entry = input.getNextEntry(); entry != null; entry = input.getNextEntry()) {
        byte[] bytes = input.readAllBytes();
        if (entry.getName().equals("fixture/physics/Entry.class")) {
          try (var resource =
              StrandedConformanceTest.class.getClassLoader().getResourceAsStream(entry.getName())) {
            if (resource == null) throw new IOException("missing physics entry");
            bytes = resource.readAllBytes();
          }
        }
        output.putNextEntry(new ZipEntry(entry.getName()));
        output.write(bytes);
        output.closeEntry();
      }
    }
    byte[] jar = result.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(jar);
    String lock =
        "{\"components\":{\"fixture.physics\":\"" + fingerprint.text() + "\"},\"libraries\":{}}";
    return new EditorResult.RegisteredLoad(
        Map.of("fixture.physics", fingerprint.text()),
        List.of("fixture.physics"),
        Optional.of(lock.getBytes(StandardCharsets.UTF_8)),
        Optional.of(
            Map.of(
                ".ae/components/" + fingerprint.digits() + ".jar", new EditorResult.Source(jar))),
        Optional.of(Map.of()));
  }
}
