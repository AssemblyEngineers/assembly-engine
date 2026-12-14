package org.assemblyengine.engine.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.reader.Reading;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Pins each rule of the stored snapshot and registry dump readers with one edit of a valid
/// canonical file: the edited file is refused at the stage that owns the rule, or accepted at a
/// limit. A rule that holds only on the file a fixture breaks all at once is not pinned by the
/// fixtures, so these cases break one rule each. The rules are those of the schemas
/// `snapshot.schema.json` and `registry-dump.schema.json` and of the chunk rules.
class StoredFileRulesTest {
  private static final String PALETTE = "[{\"block\":\"minecraft:stone\",\"properties\":{}}]";
  private static final String RUNS = "[0,4096]";
  private static final String OK_CHUNK =
      "{\"chunk\":[0,0],\"palette\":" + PALETTE + ",\"runs\":" + RUNS + ",\"status\":\"ok\"}";
  private static final String UNSAFE_CHUNK = "{\"chunk\":[1,0],\"status\":\"unsafe\"}";
  private static final String CHUNKS = "[" + OK_CHUNK + "," + UNSAFE_CHUNK + "]";

  // Two chunks side by side at height 16, so an `ok` chunk covers 256 * 16 = 4096 cells.
  private static final String SNAPSHOT =
      "{\"box\":{\"count_x\":2,\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":"
          + CHUNKS
          + ",\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":0}";

  private static final String BLOCK =
      "{\"mod\":\"minecraft\",\"states\":{\"default\":{\"axis\":\"x\"},"
          + "\"properties\":{\"axis\":[\"x\",\"y\"]}},\"traits\":{\"block_entity\":false}}";
  private static final String REGISTRY =
      "{\"blocks\":{\"minecraft:log\":"
          + BLOCK
          + "},\"game\":\"1.20.1\",\"mods\":{\"minecraft\":\"1.20.1\"}}";

  // The same snapshot with biomes on its `ok` chunk: 16 layers are 4 layers of biome cells, so
  // 4 * 4 * 4 = 64 of them.
  private static final String BIOMES =
      "{\"palette\":[\"minecraft:plains\",\"minecraft:swamp\"],\"runs\":[0,60,1,4]}";
  private static final String SNAPSHOT_WITH_BIOMES =
      SNAPSHOT.replace(
          OK_CHUNK,
          "{\"biomes\":"
              + BIOMES
              + ",\"chunk\":[0,0],\"palette\":"
              + PALETTE
              + ",\"runs\":"
              + RUNS
              + ",\"status\":\"ok\"}");

  private static final String PLAINS =
      "{\"colormap\":{\"x\":50,\"y\":173},\"grass_modifier\":\"none\",\"water_color\":4159204}";
  private static final String SWAMP =
      "{\"colormap\":{\"x\":50,\"y\":71},\"foliage_color\":6975545,\"grass_color\":5011004,"
          + "\"grass_modifier\":\"swamp\",\"water_color\":6388580}";
  private static final String DUMPED_BIOMES =
      "\"biomes\":{\"minecraft:plains\":" + PLAINS + ",\"minecraft:swamp\":" + SWAMP + "},";
  private static final String REGISTRY_WITH_BIOMES =
      REGISTRY.replace("{\"blocks\"", "{" + DUMPED_BIOMES + "\"blocks\"");

  /// One edit of a valid file: the text to replace, and what replaces it.
  private record Edit(String name, String from, String to) {}

  @Test
  void theFilesTheEditsStartFromAreAccepted() {
    assertInstanceOf(Reading.Accepted.class, read(StoredKind.SNAPSHOT, SNAPSHOT));
    assertInstanceOf(Reading.Accepted.class, read(StoredKind.REGISTRY, REGISTRY));
    assertInstanceOf(Reading.Accepted.class, read(StoredKind.SNAPSHOT, SNAPSHOT_WITH_BIOMES));
    assertInstanceOf(Reading.Accepted.class, read(StoredKind.REGISTRY, REGISTRY_WITH_BIOMES));
  }

  @TestFactory
  Stream<DynamicTest> snapshotBiomesBreakTheSchema() {
    return refused(
        StoredKind.SNAPSHOT,
        SNAPSHOT_WITH_BIOMES,
        Cause.INVALID_MEMBERS,
        List.of(
            new Edit(
                "biomes on a chunk that is not ok",
                UNSAFE_CHUNK,
                "{\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},"
                    + "\"chunk\":[1,0],\"status\":\"unsafe\"}"),
            new Edit("an empty biome palette", "[\"minecraft:plains\",\"minecraft:swamp\"]", "[]"),
            new Edit("a biome id with no namespace", "\"minecraft:plains\"", "\"plains\""),
            new Edit("a biome id in uppercase", "\"minecraft:swamp\"", "\"minecraft:Swamp\""),
            new Edit(
                "biome runs that are not numbers",
                "\"runs\":[0,60,1,4]",
                "\"runs\":[0,60,1,\"4\"]"),
            new Edit(
                "an unknown member of the biomes, after the others",
                "\"runs\":[0,60,1,4]}",
                "\"runs\":[0,60,1,4],\"zzz\":1}"),
            // A member that sorts before the two the biomes have, named as a reader might allow.
            new Edit(
                "an unknown member of the biomes, before the others",
                "{\"palette\":[\"minecraft:plains\",\"minecraft:swamp\"]",
                "{\"extra\":1,\"palette\":[\"minecraft:plains\",\"minecraft:swamp\"]")));
  }

  @TestFactory
  Stream<DynamicTest> snapshotBiomesBreakTheChunkRules() {
    return refused(
        StoredKind.SNAPSHOT,
        SNAPSHOT_WITH_BIOMES,
        Cause.INVALID_CHUNKS,
        List.of(
            new Edit("biome runs that cover one cell too few", "[0,60,1,4]", "[0,60,1,3]"),
            new Edit("biome runs that cover one cell too many", "[0,60,1,4]", "[0,60,1,5]"),
            new Edit("a biome palette index beyond the palette", "[0,60,1,4]", "[0,60,2,4]"),
            new Edit("the same biome index in two runs in a row", "[0,60,1,4]", "[0,30,0,30,1,4]"),
            new Edit(
                "a biome no run uses",
                "[\"minecraft:plains\",\"minecraft:swamp\"],\"runs\":[0,60,1,4]",
                "[\"minecraft:plains\",\"minecraft:swamp\"],\"runs\":[0,64]"),
            new Edit(
                "a biome palette that repeats a biome",
                "[\"minecraft:plains\",\"minecraft:swamp\"]",
                "[\"minecraft:plains\",\"minecraft:plains\"]"),
            new Edit(
                "biomes on some ok chunks and not all",
                UNSAFE_CHUNK,
                "{\"chunk\":[1,0],\"palette\":"
                    + PALETTE
                    + ",\"runs\":"
                    + RUNS
                    + ",\"status\":\"ok\"}")));
  }

  @TestFactory
  Stream<DynamicTest> registryBiomesBreakTheSchema() {
    return refused(
        StoredKind.REGISTRY,
        REGISTRY_WITH_BIOMES,
        Cause.INVALID_MEMBERS,
        List.of(
            new Edit("no biome at all", DUMPED_BIOMES, "\"biomes\":{},"),
            // The new id sorts before the other, so the file stays in canonical order.
            new Edit("a biome id with no namespace", "\"minecraft:plains\":", "\"aaa\":"),
            new Edit("a biome id in uppercase", "\"minecraft:plains\":", "\"minecraft:Plains\":"),
            new Edit(
                "a water color past 24 bits",
                "\"water_color\":4159204",
                "\"water_color\":16777216"),
            new Edit("a negative water color", "\"water_color\":4159204", "\"water_color\":-1"),
            new Edit(
                "a grass color past 24 bits",
                "\"grass_color\":5011004",
                "\"grass_color\":16777216"),
            new Edit("a negative grass color", "\"grass_color\":5011004", "\"grass_color\":-1"),
            new Edit(
                "a foliage color past 24 bits",
                "\"foliage_color\":6975545",
                "\"foliage_color\":16777216"),
            new Edit(
                "a negative foliage color", "\"foliage_color\":6975545", "\"foliage_color\":-1"),
            new Edit(
                "a colormap x past 255",
                "\"colormap\":{\"x\":50,\"y\":173",
                "\"colormap\":{\"x\":256,\"y\":173"),
            new Edit(
                "a negative colormap x",
                "\"colormap\":{\"x\":50,\"y\":173",
                "\"colormap\":{\"x\":-1,\"y\":173"),
            new Edit(
                "a colormap y past 255",
                "\"colormap\":{\"x\":50,\"y\":173",
                "\"colormap\":{\"x\":50,\"y\":256"),
            new Edit(
                "a negative colormap y",
                "\"colormap\":{\"x\":50,\"y\":173",
                "\"colormap\":{\"x\":50,\"y\":-1"),
            new Edit(
                "a grass modifier that is no name",
                "\"grass_modifier\":\"none\"",
                "\"grass_modifier\":\"None\""),
            new Edit(
                "a biome with no colormap",
                "{\"colormap\":{\"x\":50,\"y\":173},\"grass_modifier\":\"none\"",
                "{\"grass_modifier\":\"none\""),
            new Edit("a biome with no water color", ",\"water_color\":4159204", ""),
            new Edit("an unknown member of a colormap", "\"y\":173}", "\"y\":173,\"z\":1}"),
            new Edit(
                "an unknown member of a biome",
                "\"grass_modifier\":\"none\",",
                "\"grass_modifier\":\"none\",\"sky_color\":1,")));
  }

  @TestFactory
  Stream<DynamicTest> snapshotAndRegistryBiomeLimitsAreAccepted() {
    return Stream.concat(
        accepted(
            StoredKind.REGISTRY,
            REGISTRY_WITH_BIOMES,
            List.of(
                new Edit("a water color of 0", "\"water_color\":4159204", "\"water_color\":0"),
                new Edit(
                    "a water color of 24 bits",
                    "\"water_color\":4159204",
                    "\"water_color\":16777215"),
                new Edit("a grass color of 0", "\"grass_color\":5011004", "\"grass_color\":0"),
                new Edit(
                    "a grass color of 24 bits",
                    "\"grass_color\":5011004",
                    "\"grass_color\":16777215"),
                new Edit(
                    "a foliage color of 0", "\"foliage_color\":6975545", "\"foliage_color\":0"),
                new Edit(
                    "a foliage color of 24 bits",
                    "\"foliage_color\":6975545",
                    "\"foliage_color\":16777215"),
                new Edit(
                    "a colormap at 0 and 0",
                    "\"colormap\":{\"x\":50,\"y\":173",
                    "\"colormap\":{\"x\":0,\"y\":0"),
                new Edit(
                    "a colormap at 255 and 255",
                    "\"colormap\":{\"x\":50,\"y\":173",
                    "\"colormap\":{\"x\":255,\"y\":255"))),
        accepted(
            StoredKind.SNAPSHOT,
            SNAPSHOT_WITH_BIOMES,
            List.of(
                new Edit(
                    "biomes of one biome in one run",
                    "{\"palette\":[\"minecraft:plains\",\"minecraft:swamp\"],\"runs\":[0,60,1,4]}",
                    "{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]}"),
                new Edit(
                    "biomes on every ok chunk of a snapshot of two",
                    UNSAFE_CHUNK,
                    "{\"biomes\":{\"palette\":[\"minecraft:plains\"],\"runs\":[0,64]},"
                        + "\"chunk\":[1,0],\"palette\":"
                        + PALETTE
                        + ",\"runs\":"
                        + RUNS
                        + ",\"status\":\"ok\"}"))));
  }

  @TestFactory
  Stream<DynamicTest> snapshotMembersBreakTheSchema() {
    return refused(
        StoredKind.SNAPSHOT,
        SNAPSHOT,
        Cause.INVALID_MEMBERS,
        List.of(
            new Edit("height not a multiple of 16", "\"height\":16", "\"height\":24"),
            new Edit("height zero", "\"height\":16", "\"height\":0"),
            new Edit("height a string", "\"height\":16", "\"height\":\"16\""),
            new Edit("tick negative", "\"tick\":0", "\"tick\":-1"),
            new Edit("tick a string", "\"tick\":0", "\"tick\":\"0\""),
            new Edit("min_y missing", "\"min_y\":0,", ""),
            new Edit("dimension with no namespace", "\"minecraft:overworld\"", "\"overworld\""),
            new Edit("dimension in uppercase", "minecraft:overworld", "minecraft:Overworld"),
            new Edit(
                "dimension of 257 characters",
                "minecraft:overworld",
                "minecraft:" + "a".repeat(247)),
            new Edit("unknown member of the file", "\"tick\":0}", "\"tick\":0,\"zzz\":1}"),
            new Edit("unknown member of the box", "\"cz\":0}", "\"cz\":0,\"zzz\":1}"),
            new Edit(
                "unknown member of a chunk",
                "\"status\":\"unsafe\"}",
                "\"status\":\"unsafe\",\"zzz\":1}"),
            new Edit(
                "unknown member of a content",
                "\"properties\":{}}",
                "\"properties\":{},\"zzz\":1}"),
            new Edit("box count zero", "\"count_x\":2", "\"count_x\":0"),
            new Edit("box count of 2,113", "\"count_x\":2", "\"count_x\":2113"),
            new Edit("box cx beyond the range", "\"cx\":0", "\"cx\":1875001"),
            new Edit(
                "box cx of 2 to the 32, which an int holds as 0", "\"cx\":0", "\"cx\":4294967296"),
            new Edit("box cx of minus 2 to the 32", "\"cx\":0", "\"cx\":-4294967296"),
            new Edit("no chunks", CHUNKS, "[]"),
            new Edit("a chunk with three coordinates", "\"chunk\":[0,0]", "\"chunk\":[0,0,0]"),
            new Edit("a chunk cx of 2 to the 32", "\"chunk\":[0,0]", "\"chunk\":[4294967296,0]"),
            new Edit("a chunk cz of 2 to the 32", "\"chunk\":[1,0]", "\"chunk\":[1,4294967296]"),
            new Edit("a status that is none of the four", "\"unsafe\"", "\"weird\""),
            new Edit(
                "a status that only starts with ok", "\"status\":\"ok\"", "\"status\":\"okay\""),
            new Edit(
                "an unsafe chunk with runs only",
                UNSAFE_CHUNK,
                "{\"chunk\":[1,0],\"runs\":[0,4096],\"status\":\"unsafe\"}"),
            new Edit(
                "an unsafe chunk with a palette only",
                UNSAFE_CHUNK,
                "{\"chunk\":[1,0],\"palette\":" + PALETTE + ",\"status\":\"unsafe\"}"),
            new Edit("an empty palette", PALETTE, "[]"),
            new Edit("empty runs", RUNS, "[]"),
            new Edit("a single run value", RUNS, "[0]"),
            new Edit("a negative run value", RUNS, "[0,-1]"),
            new Edit("an empty block id", "\"block\":\"minecraft:stone\"", "\"block\":\"\""),
            new Edit(
                "a property name in uppercase",
                "\"properties\":{}",
                "\"properties\":{\"Facing\":\"north\"}"),
            new Edit(
                "a property value in uppercase",
                "\"properties\":{}",
                "\"properties\":{\"facing\":\"North\"}"),
            new Edit(
                "a property name of 65 characters",
                "\"properties\":{}",
                "\"properties\":{\"" + "a".repeat(65) + "\":\"x\"}"),
            new Edit(
                "a payload that is not base64",
                "\"block\":\"minecraft:stone\"",
                "\"block\":\"minecraft:stone\",\"payload\":\"abc\"")));
  }

  @TestFactory
  Stream<DynamicTest> snapshotChunksBreakTheChunkRules() {
    return refused(
        StoredKind.SNAPSHOT,
        SNAPSHOT,
        Cause.INVALID_CHUNKS,
        List.of(
            new Edit("one chunk for a box of two", "," + UNSAFE_CHUNK, ""),
            // The third chunk of a box two wide is [0, 1], so it is in its place in the order.
            new Edit(
                "a third chunk for a box of two, in the order",
                UNSAFE_CHUNK,
                UNSAFE_CHUNK + ",{\"chunk\":[0,1],\"status\":\"unsafe\"}"),
            new Edit(
                "a chunk with the wrong cz",
                UNSAFE_CHUNK,
                "{\"chunk\":[1,1],\"status\":\"unsafe\"}"),
            new Edit(
                "a chunk with the wrong cx",
                UNSAFE_CHUNK,
                "{\"chunk\":[2,0],\"status\":\"unsafe\"}"),
            new Edit("a box count that is not the chunks", "\"count_x\":2", "\"count_x\":2112"),
            new Edit("a palette index of 2 to the 32", RUNS, "[4294967296,4096]"),
            new Edit("a palette index beyond the palette", RUNS, "[1,4096]"),
            new Edit("runs that cover one cell too many", RUNS, "[0,4097]"),
            new Edit("runs that cover one cell too few", RUNS, "[0,4095]"),
            new Edit("runs that are not pairs", RUNS, "[0,4096,0]"),
            new Edit("the same index in two runs in a row", RUNS, "[0,2048,0,2048]"),
            new Edit(
                "a palette entry no run uses",
                PALETTE,
                "[{\"block\":\"minecraft:stone\",\"properties\":{}},"
                    + "{\"block\":\"minecraft:dirt\",\"properties\":{}}]"),
            new Edit(
                "a palette that repeats an entry",
                PALETTE,
                "[{\"block\":\"minecraft:stone\",\"properties\":{}},"
                    + "{\"block\":\"minecraft:stone\",\"properties\":{}}]")));
  }

  @TestFactory
  Stream<DynamicTest> snapshotLimitsAreAccepted() {
    return accepted(
        StoredKind.SNAPSHOT,
        SNAPSHOT,
        List.of(
            new Edit(
                "dimension of 256 characters",
                "minecraft:overworld",
                "minecraft:" + "a".repeat(246)),
            new Edit(
                "a property name of 64 characters",
                "\"properties\":{}",
                "\"properties\":{\"" + "a".repeat(64) + "\":\"x\"}"),
            new Edit(
                "a payload of one base64 group",
                "\"block\":\"minecraft:stone\"",
                "\"block\":\"minecraft:stone\",\"payload\":\"abcd\""),
            new Edit("a tick beyond 2 to the 53", "\"tick\":0", "\"tick\":9007199254740993")));
  }

  @TestFactory
  Stream<DynamicTest> registryMembersBreakTheSchema() {
    return refused(
        StoredKind.REGISTRY,
        REGISTRY,
        Cause.INVALID_MEMBERS,
        List.of(
            new Edit("an empty game", "\"game\":\"1.20.1\"", "\"game\":\"\""),
            new Edit("a game that is not a string", "\"game\":\"1.20.1\"", "\"game\":1"),
            new Edit("no mods", "\"mods\":{\"minecraft\":\"1.20.1\"}", "\"mods\":{}"),
            new Edit(
                "an empty mod version",
                "\"mods\":{\"minecraft\":\"1.20.1\"}",
                "\"mods\":{\"minecraft\":\"\"}"),
            new Edit("no blocks", "\"minecraft:log\":" + BLOCK, ""),
            new Edit("a block id in uppercase", "minecraft:log", "Minecraft:log"),
            new Edit("an empty family mod", "\"mod\":\"minecraft\"", "\"mod\":\"\""),
            new Edit("a family with no traits", ",\"traits\":{\"block_entity\":false}", ""),
            new Edit(
                "a property name in uppercase",
                "\"properties\":{\"axis\"",
                "\"properties\":{\"Axis\""),
            new Edit("a property value in uppercase", "[\"x\",\"y\"]", "[\"x\",\"Y\"]"),
            new Edit(
                "a property name of 65 characters",
                "\"properties\":{\"axis\"",
                "\"properties\":{\"" + "a".repeat(65) + "\""),
            new Edit(
                "a property value of 65 characters",
                "[\"x\",\"y\"]",
                "[\"x\",\"" + "a".repeat(65) + "\"]"),
            new Edit("a property of one value", "[\"x\",\"y\"]", "[\"x\"]"),
            new Edit("a property that repeats a value", "[\"x\",\"y\"]", "[\"x\",\"x\"]"),
            new Edit(
                "a default name in uppercase", "\"default\":{\"axis\"", "\"default\":{\"Axis\""),
            new Edit("a default value in uppercase", "{\"axis\":\"x\"}", "{\"axis\":\"X\"}"),
            new Edit("a default value that is a number", "{\"axis\":\"x\"}", "{\"axis\":1}"),
            new Edit(
                "block_entity a string", "\"block_entity\":false", "\"block_entity\":\"false\""),
            new Edit("block_entity a number", "\"block_entity\":false", "\"block_entity\":0"),
            new Edit("block_entity null", "\"block_entity\":false", "\"block_entity\":null"),
            new Edit(
                "unknown member of the dump",
                "\"mods\":{\"minecraft\":\"1.20.1\"}}",
                "\"mods\":{\"minecraft\":\"1.20.1\"},\"zzz\":1}"),
            new Edit(
                "unknown member of a family",
                "\"traits\":{\"block_entity\":false}}",
                "\"traits\":{\"block_entity\":false},\"zzz\":1}"),
            new Edit(
                "unknown member of the states",
                "\"properties\":{\"axis\":[\"x\",\"y\"]}}",
                "\"properties\":{\"axis\":[\"x\",\"y\"]},\"zzz\":1}"),
            new Edit(
                "unknown member of the traits",
                "\"block_entity\":false}",
                "\"block_entity\":false,\"zzz\":1}"),
            new Edit("a support of no rule", "\"block_entity\":false}", support("")),
            new Edit(
                "a support direction that is not one of the six",
                "\"block_entity\":false}",
                support("{\"direction\":\"sideways\",\"when\":{}}")),
            new Edit(
                "a support rule with no direction",
                "\"block_entity\":false}",
                support("{\"when\":{}}")),
            new Edit(
                "a support rule with no when",
                "\"block_entity\":false}",
                support("{\"direction\":\"down\"}")),
            new Edit(
                "a support value in uppercase",
                "\"block_entity\":false}",
                support("{\"direction\":\"down\",\"when\":{\"axis\":\"X\"}}")),
            new Edit(
                "unknown member of a support rule",
                "\"block_entity\":false}",
                support("{\"direction\":\"down\",\"when\":{},\"zzz\":1}"))));
  }

  // The traits with a support trait of the rules, in place of the end of the traits.
  private static String support(String rules) {
    return "\"block_entity\":false,\"support\":[" + rules + "]}";
  }

  @TestFactory
  Stream<DynamicTest> registryLimitsAreAccepted() {
    return accepted(
        StoredKind.REGISTRY,
        REGISTRY,
        List.of(
            new Edit(
                "a property name of 64 characters",
                "\"properties\":{\"axis\"",
                "\"properties\":{\"" + "a".repeat(64) + "\""),
            new Edit(
                "a property value of 64 characters",
                "[\"x\",\"y\"]",
                "[\"x\",\"" + "a".repeat(64) + "\"]"),
            new Edit("a default state that names no property", "{\"axis\":\"x\"}", "{}"),
            new Edit(
                "a support trait of two rules",
                "\"block_entity\":false}",
                support(
                    "{\"direction\":\"down\",\"when\":{\"axis\":\"x\"}},"
                        + "{\"direction\":\"west\",\"when\":{\"axis\":\"y\"}}"))));
  }

  private static Stream<DynamicTest> refused(
      StoredKind kind, String base, Cause cause, List<Edit> edits) {
    return edits.stream()
        .map(edit ->
            dynamicTest(
                edit.name(),
                () -> {
                  Reading<String> reading = read(kind, apply(base, edit));

                  assertEquals(
                      cause, assertInstanceOf(Reading.Refused.class, reading).refusal().cause());
                }));
  }

  private static Stream<DynamicTest> accepted(StoredKind kind, String base, List<Edit> edits) {
    return edits.stream()
        .map(edit ->
            dynamicTest(
                edit.name(),
                () -> assertInstanceOf(Reading.Accepted.class, read(kind, apply(base, edit)))));
  }

  // The edit must change the file, or the case would pass without testing its rule.
  private static String apply(String base, Edit edit) {
    String edited = base.replace(edit.from(), edit.to());
    assertNotEquals(base, edited, edit.name() + " does not change the file");
    return edited;
  }

  private static Reading<String> read(StoredKind kind, String file) {
    byte[] bytes = file.getBytes(StandardCharsets.UTF_8);
    return StoreReader.read(kind, kind.fileName(StoreReader.digest(bytes)), bytes);
  }
}
