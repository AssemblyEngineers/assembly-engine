package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.plan.directory.Staging;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the relationships among cell files, ownership, write order and stage requests.
class PlanReaderLayoutTest {
  private static final String ORIGIN_CHUNK = "cells/c.0.0.json";
  private static final String REGISTRY = "registry.json";
  private static final String ORDER = "order.json";
  private static final String STAGES = "stages.json";
  private static final String AIR = "{\"block\":\"minecraft:air\",\"properties\":{}}";
  private static final String STONE = "{\"block\":\"minecraft:stone\",\"properties\":{}}";
  private static final String DIRT = "{\"block\":\"minecraft:dirt\",\"properties\":{}}";
  private static final String GRASS = "{\"block\":\"minecraft:grass\",\"properties\":{}}";
  private static final String FLOOR_OWNER = "{\"element\":\"floor\",\"role\":\"core:base\"}";
  private static final String GATE_OWNER = "{\"element\":\"gate\",\"role\":\"test:edge\"}";
  private static final String BASE_ROLE = "{\"core:base\":{\"class\":\"body\",\"scoped\":false}}";
  private static final String STAGED_ROLES =
      "{\"core:base\":{\"class\":\"body\",\"scoped\":false},"
          + "\"test:edge\":{\"class\":\"edge\",\"scoped\":true}}";
  private static final JsonString PRINT = new JsonString(Fingerprint.of(new byte[0]).text());

  @TempDir Path site;

  @Test
  void assemblesChunkCellsAndRequestStagesInTheirRespectiveOrders() throws IOException {
    String id = seal(stagedFiles(), STAGED_ROLES);

    PlanReading.Accepted plan = accepted(id);
    var cells = plan.cells();
    var clear = new Position(0, 0, 0);
    var foundation = new Position(-1, 0, 0);
    var scoped = new Position(-1, 1, 0);
    var adopted = new Position(1, 0, 0);
    assertEquals(id, plan.planId());
    assertEquals(
        List.of(
            List.of(
                new Cell(new Position(3, 0, 0), PlanData.AIR, PlanData.STONE),
                new Cell(new Position(3, 1, 0), PlanData.AIR, PlanData.grass())),
            List.of(
                new Cell(clear, PlanData.STONE, PlanData.AIR),
                new Cell(foundation, PlanData.AIR, PlanData.STONE)),
            List.of(
                new Cell(new Position(1, 1, 0), PlanData.AIR, PlanData.grass()),
                new Cell(scoped, PlanData.AIR, PlanData.grass()))),
        cells.units());
    assertEquals(
        List.of(
            new PlanReading.Confirm(new Position(-2, 0, 1), PlanData.DIRT, "floor"),
            new PlanReading.Confirm(adopted, PlanData.STONE, "gate")),
        cells.confirms());
    assertEquals(List.of(new Position(-1, 0, 1), new Position(2, 0, 0)), cells.conflicts());
    assertEquals(Map.of(scoped, List.of("wall", "floor")), cells.coOwners());
    assertEquals(
        new PlanCell.Owner("gate", new PlanCell.Role("test:edge", "edge", true)),
        cells.owners().get(adopted));
    assertEquals(Map.of(scoped, "test:edge"), cells.scopedWrites());
    assertEquals(
        List.of("minecraft:air", "minecraft:dirt", "minecraft:grass", "minecraft:stone"),
        List.copyOf(plan.families().keySet()));
    assertEquals(Optional.of(new Staging(4, List.of(2, 1))), plan.staging());
    assertEquals(
        new PlanReading.Supports(
            List.of(adopted), List.of(List.of(), List.of(foundation, adopted))),
        plan.supports());
  }

  @Test
  void stageViewsSharePlanMetadataAndKeepOnlyTheirOwnCells() throws IOException {
    var plan = accepted(seal(stagedFiles(), STAGED_ROLES));
    var first = plan.stage(0);
    var second = plan.request(OptionalInt.of(1)).orElseThrow();
    var scoped = new Position(-1, 1, 0);

    assertEquals(plan.cells().units().subList(0, 2), first.cells().units());
    assertEquals(plan.cells().units().subList(2, 3), second.cells().units());
    assertEquals(plan.cells().confirms(), first.cells().confirms());
    assertEquals(List.of(), second.cells().confirms());
    assertEquals(List.of(), first.cells().conflicts());
    assertEquals(List.of(), second.cells().conflicts());
    assertEquals(Map.of(), first.cells().coOwners());
    assertEquals(Map.of(scoped, List.of("wall", "floor")), second.cells().coOwners());
    assertEquals(Map.of(), first.cells().scopedWrites());
    assertEquals(Map.of(scoped, "test:edge"), second.cells().scopedWrites());
    assertEquals(plan.supports().stages().get(1), second.supports());
    assertSame(plan.metadata(), first.metadata());
    assertSame(plan.metadata(), second.metadata());
    assertSame(plan.families(), first.metadata().families());
    assertSame(plan.families(), second.metadata().families());
    assertSame(plan.declared(), second.declared());
    assertEquals(OptionalInt.of(0), first.stageNumber());
    assertEquals(OptionalInt.of(1), second.stageNumber());
  }

  /// The grass stands on a write in its own stage, a write in another stage or a confirm.
  private static Map<String, String> stagedFiles() {
    var files = new LinkedHashMap<String, String>();
    files.put(
        ORIGIN_CHUNK,
        """
        [
          {"at":[0,0,0],"from":%s,"kind":"clear","owner":null},
          {"at":[1,0,0],"from":%s,"kind":"confirm","owner":%s},
          {"at":[2,0,0],"elements":["floor","wall"],"kind":"conflict"},
          %s,
          %s,
          %s
        ]
        """
            .formatted(
                STONE,
                STONE,
                GATE_OWNER,
                write("[3,0,0]", FLOOR_OWNER, STONE),
                write("[1,1,0]", "null", GRASS),
                write("[3,1,0]", "null", GRASS)));
    files.put(
        "cells/c.-1.0.json",
        """
        [
          %s,
          {"at":[-2,0,1],"from":%s,"kind":"confirm","owner":%s},
          {"at":[-1,0,1],"elements":["floor","gate"],"kind":"conflict"},
          {"at":[-1,1,0],"co_owners":["wall","floor"],"from":%s,"kind":"write","owner":%s,"to":%s}
        ]
        """
            .formatted(
                write("[-1,0,0]", FLOOR_OWNER, STONE), DIRT, FLOOR_OWNER, AIR, GATE_OWNER, GRASS));
    files.put(ORDER, "{\"units\":[[[3,0,0],[3,1,0]],[[0,0,0],[-1,0,0]],[[1,1,0],[-1,1,0]]]}");
    files.put(STAGES, "{\"max_cells\":4,\"stages\":[2,1]}");
    return files;
  }

  @Test
  void firstFailureFollowsRegistryChunksOwnershipOrderAndStages() throws IOException {
    var files = new LinkedHashMap<String, String>();
    String laterChunk = "cells/c.1.0.json";
    files.put(REGISTRY, "{}");
    files.put(
        ORIGIN_CHUNK,
        "[" + write("[0,0,0]", "{\"element\":\"missing\",\"role\":\"core:base\"}", STONE) + "]");
    files.put(laterChunk, "[{\"kind\":\"invalid\"}]");
    files.put(ORDER, "{\"units\":[[]]}");
    files.put(STAGES, "{\"max_cells\":1,\"stages\":[0]}");
    files.put("downgrades.json", "{}");

    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "registry.json the file must have the member blocks");
    files.remove(REGISTRY);
    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        laterChunk + " /0/kind must be write, clear, confirm or conflict");
    files.remove(laterChunk);
    assertRefusal(
        seal(files, BASE_ROLE), Cause.INVALID_CELLS, "a cell is owned by missing, no element");
    files.put(ORIGIN_CHUNK, "[" + write("[0,0,0]", FLOOR_OWNER, STONE) + "]");
    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "order.json /units/0 must hold at least 1 elements");
    files.put(ORDER, "{\"units\":[[[0,0,0]]]}");
    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "stages.json /stages/0 must be from 1 to 9223372036854775807");
    files.put(STAGES, "{\"max_cells\":1,\"stages\":[1]}");
    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "downgrades.json the file must have the member downgrades");
  }

  @Test
  void comparesFingerprintsBeforeValidatingTheRegistryAndCells() throws IOException {
    String id = seal(Map.of(REGISTRY, "{}", ORIGIN_CHUNK, "[{}]", ORDER, "{\"units\":[]}"), "{}");
    Files.writeString(site.resolve(".ae/plans").resolve(id).resolve(REGISTRY), "[]");

    assertRefusal(
        id, Cause.FINGERPRINT_MISMATCH, "registry.json is not the file the manifest lists");
  }

  @Test
  void checksCellSchemaBeforeCheckingTheChunkCoordinateRange() throws IOException {
    var files = new LinkedHashMap<String, String>();
    String chunk = "cells/c.9223372036854775808.0.json";
    files.put(chunk, "[{}]");
    files.put(ORDER, "{\"units\":[[[0,0,0]]]}");

    assertRefusal(
        seal(files, BASE_ROLE), Cause.INVALID_MEMBERS, chunk + " /0 must have the member kind");
    files.put(chunk, "[" + write("[0,0,0]", FLOOR_OWNER, STONE) + "]");
    assertRefusal(
        seal(files, BASE_ROLE), Cause.WRONG_FILES, chunk + " names a chunk beyond the integers");
  }

  @Test
  void choosesOwnershipRefusalByChunkPath() throws IOException {
    var files = new LinkedHashMap<String, String>();
    files.put(
        "cells/c.2.0.json",
        "[" + write("[32,0,0]", "{\"element\":\"absent\",\"role\":\"core:base\"}", STONE) + "]");
    files.put(
        "cells/c.10.0.json",
        "[" + write("[160,0,0]", "{\"element\":\"floor\",\"role\":\"test:missing\"}", STONE) + "]");
    files.put(ORDER, "{\"units\":[[[32,0,0],[160,0,0]]]}");

    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_CELLS,
        "a cell is owned under test:missing, no listed role");
  }

  @Test
  void checksAllStageCountsBeforeFittingTheFirstStage() throws IOException {
    var files = new LinkedHashMap<String, String>();
    files.put(ORIGIN_CHUNK, "[" + write("[0,0,0]", FLOOR_OWNER, STONE) + "]");
    files.put(ORDER, "{\"units\":[[[0,0,0]]]}");
    files.put(STAGES, "{\"max_cells\":1,\"stages\":[9223372036854775807,0]}");

    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "stages.json /stages/1 must be from 1 to 9223372036854775807");
    files.put(STAGES, "{\"max_cells\":1,\"stages\":[9223372036854775807,1]}");
    assertRefusal(
        seal(files, BASE_ROLE), Cause.INVALID_CELLS, "stages.json does not add up to the units");
  }

  @Test
  void enforcesTheUnitSizeLimitBeforeReadingUnitPositions() throws IOException {
    var files = new LinkedHashMap<String, String>();
    files.put(ORIGIN_CHUNK, "[" + write("[0,0,0]", FLOOR_OWNER, STONE) + "]");
    String positions = "[0,0,0],".repeat(4095) + "[0,0,0]";
    files.put(ORDER, "{\"units\":[[" + positions + "]]}");

    assertRefusal(seal(files, BASE_ROLE), Cause.INVALID_CELLS, "order.json holds a position twice");
    files.put(ORDER, "{\"units\":[[" + positions + ",[0,0,0]]]}");
    assertRefusal(
        seal(files, BASE_ROLE),
        Cause.INVALID_MEMBERS,
        "order.json /units/0 must hold at most 4096 cells");
  }

  private PlanReading.Accepted accepted(String id) throws IOException {
    return switch (PlanReader.read(site, id)) {
      case Reading.Accepted(var plan) -> plan;
      case Reading.Refused(var refusal) -> throw new AssertionError(refusal);
    };
  }

  private void assertRefusal(String id, Cause cause, String reason) throws IOException {
    var refused = assertInstanceOf(Reading.Refused.class, PlanReader.read(site, id));
    assertEquals(new Refusal(cause, reason), refused.refusal());
  }

  /// Seals the exact bytes so each case reaches the check it tests without running the planner.
  private String seal(Map<String, String> files, String roles) throws IOException {
    var bytes = new LinkedHashMap<String, byte[]>();
    files.forEach((path, content) -> bytes.put(path, CanonicalJson.write(json(content))));
    bytes.putIfAbsent(REGISTRY, PlanData.supported().toBytes());
    var prints = new LinkedHashMap<String, JsonValue>();
    bytes.forEach((path, value) -> prints.put(path, new JsonString(Fingerprint.of(value).text())));

    var identity = new LinkedHashMap<String, JsonValue>();
    identity.put("blocking", json("true"));
    identity.put("dimension", new JsonString("minecraft:overworld"));
    identity.put("elements", json("[\"floor\",\"gate\",\"wall\"]"));
    identity.put("files", new JsonObject(prints));
    identity.put("model", PRINT);
    identity.put("roles", json(roles));
    String id = "p-" + Fingerprint.of(new JsonObject(identity)).digits().substring(0, 16);
    identity.put("plan_id", new JsonString(id));
    identity.put(
        "info",
        new JsonObject(
            Map.of("engine", new JsonObject(Map.of("build", PRINT)), "snapshot", PRINT)));

    Path directory = site.resolve(".ae/plans").resolve(id);
    for (Map.Entry<String, byte[]> file : bytes.entrySet()) {
      Path path = directory.resolve(file.getKey());
      Files.createDirectories(path.getParent());
      Files.write(path, file.getValue());
    }
    Files.write(directory.resolve("manifest.json"), CanonicalJson.write(new JsonObject(identity)));
    return id;
  }

  private static JsonValue json(String text) {
    return assertInstanceOf(
            ReadResult.Accepted.class,
            CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static String write(String at, String owner, String to) {
    return "{\"at\":%s,\"from\":%s,\"kind\":\"write\",\"owner\":%s,\"to\":%s}"
        .formatted(at, AIR, owner, to);
  }
}
