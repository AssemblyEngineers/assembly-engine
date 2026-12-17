package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how a design cells request is answered: the order of its checks, the shape and the box it
/// accepts, the result it gives from the compile as it is handed over, and the file it writes,
/// which is the runs inside the box under the digest of its own bytes.
class DesignCellsRequestTest {
  private static final String COMPILE = "0123456789abcdef".repeat(4);
  private static final String OTHER = "fedcba9876543210".repeat(4);
  private static final String REGION = "{\"max\":[5,5,5],\"min\":[0,0,0]}";

  @TempDir Path site;

  private static DesignCells.Owned stone(long x, long y, long z, long length) {
    return new DesignCells.Owned(
        x,
        y,
        z,
        length,
        DesignCells.Role.WRITE,
        "minecraft:stone",
        Map.of(),
        "floor",
        false,
        false);
  }

  private static RetainedCompile compile(DesignCells.Run... runs) {
    var design = Optional.of(LazyDesign.of(new DesignCells(List.of(runs))));
    return new RetainedCompile.Bound(COMPILE, false, Map.of("floor.ae", 3), design);
  }

  /// A compile that bound and did not lower its elements.
  private static RetainedCompile unlowered() {
    return new RetainedCompile.Bound(COMPILE, true, Map.of("floor.ae", 3), Optional.empty());
  }

  private static JsonValue json(String text) {
    // Any layout, since a request that arrives is not asked to be canonical.
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static JsonValue params(String compile, String region) {
    return json("{\"compile\":\"" + compile + "\",\"region\":" + region + "}");
  }

  private SceneReply answer(JsonValue params, RetainedCompile retained) throws IOException {
    return DesignCellsRequest.answer(site, params, retained);
  }

  /// The error of a refusal as canonical JSON text.
  private static String error(SceneReply reply) {
    var refused = assertInstanceOf(SceneReply.Refused.class, reply);
    return new String(CanonicalJson.write(refused.error()), StandardCharsets.UTF_8);
  }

  private static String finding(String cause) {
    return "{\"code\":-32602,\"data\":{\"finding\":{\"cause\":\""
        + cause
        + "\",\"code\":\"AE7006\",\"message\":\"The scene request ae/scene/designCells cannot be"
        + " answered: "
        + cause
        + ".\",\"name\":\"ae/scene/designCells\"}},\"message\":\"Invalid params\"}";
  }

  private static final String INVALID = "{\"code\":-32602,\"message\":\"Invalid params\"}";
  private static final String MODIFIED = "{\"code\":-32801,\"message\":\"Content modified\"}";

  private void assertNothingWritten() {
    assertFalse(Files.exists(site.resolve(".ae")));
  }

  @Test
  void parametersThatAreNotExactlyACompileIdentityAndABoxAreInvalidAndWriteNothing()
      throws Exception {
    List<String> broken =
        List.of(
            "[]",
            "null",
            "{\"region\":" + REGION + "}",
            "{\"compile\":\"" + COMPILE + "\"}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":" + REGION + ",\"extra\":1}",
            "{\"compile\":null,\"region\":" + REGION + "}",
            "{\"compile\":7,\"region\":" + REGION + "}",
            "{\"compile\":\""
                + COMPILE.toUpperCase(java.util.Locale.ROOT)
                + "\",\"region\":"
                + REGION
                + "}",
            "{\"compile\":\"" + COMPILE.substring(1) + "\",\"region\":" + REGION + "}",
            "{\"compile\":\"" + COMPILE + "0\",\"region\":" + REGION + "}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":[]}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,5,5]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"min\":[0,0,0]}}",
            "{\"compile\":\""
                + COMPILE
                + "\",\"region\":{\"max\":[5,5,5],\"min\":[0,0,0],\"x\":1}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,5],\"min\":[0,0,0]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,5,5,5],\"min\":[0,0,0]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,5,5],\"min\":[0,0]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,5,5],\"min\":[0,0,\"0\"]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":[5,null,5],\"min\":[0,0,0]}}",
            "{\"compile\":\"" + COMPILE + "\",\"region\":{\"max\":{},\"min\":[0,0,0]}}");

    for (String text : broken) {
      assertEquals(INVALID, error(answer(json(text), compile())), text);
    }

    assertNothingWritten();
  }

  @Test
  void aBoxWhoseMinimumIsPastItsMaximumOnAnyAxisOrWhoseCoordinateIsOutOfRangeIsAnErrorOfTheRegion()
      throws Exception {
    List<String> boxes =
        List.of(
            "{\"max\":[0,5,5],\"min\":[1,0,0]}",
            "{\"max\":[5,0,5],\"min\":[0,1,0]}",
            "{\"max\":[5,5,0],\"min\":[0,0,1]}",
            "{\"max\":[5,5,5],\"min\":[-30000001,0,0]}",
            "{\"max\":[5,5,5],\"min\":[0,-30000001,0]}",
            "{\"max\":[5,5,5],\"min\":[0,0,-30000001]}",
            "{\"max\":[30000001,5,5],\"min\":[0,0,0]}",
            "{\"max\":[5,30000001,5],\"min\":[0,0,0]}",
            "{\"max\":[5,5,30000001],\"min\":[0,0,0]}",
            "{\"max\":[5,5,5],\"min\":[-9223372036854775808,0,0]}");

    for (String box : boxes) {
      assertEquals(finding("region"), error(answer(params(COMPILE, box), compile())), box);
    }

    assertNothingWritten();
  }

  @Test
  void aBoxAtTheLimitsOfTheWorldIsAccepted() throws Exception {
    String box = "{\"max\":[30000000,30000000,30000000],\"min\":[-30000000,-30000000,-30000000]}";

    var reply = answer(params(COMPILE, box), compile(stone(1, 1, 1, 1)));

    assertInstanceOf(SceneReply.Result.class, reply);
  }

  @Test
  void aBoxWhoseMinimumEqualsItsMaximumOnEveryAxisIsOneCell() throws Exception {
    String box = "{\"max\":[2,3,4],\"min\":[2,3,4]}";

    var reply =
        assertInstanceOf(
            SceneReply.Result.class,
            answer(params(COMPILE, box), compile(stone(0, 3, 4, 5), stone(0, 3, 5, 5))));

    byte[] file = Files.readAllBytes(site.resolve(path((JsonObject) reply.value())));
    assertEquals(
        "{\"region\":{\"max\":[2,3,4],\"min\":[2,3,4]},\"runs\":[{\"block\":\"minecraft:stone\","
            + "\"held\":false,\"in_place\":false,\"length\":1,\"owner\":\"floor\","
            + "\"properties\":{},\"role\":\"write\",\"x\":2,\"y\":3,\"z\":4}]}",
        new String(file, StandardCharsets.UTF_8));
  }

  @Test
  void theChecksComeInTheOrderOfTheShapeTheBoxTheCompileAndTheStore() throws Exception {
    String backwards = "{\"max\":[0,0,0],\"min\":[1,0,0]}";
    Path elsewhere = Files.createDirectories(site.resolve("elsewhere"));
    Files.createDirectories(site.resolve(".ae"));
    Files.createSymbolicLink(site.resolve(".ae/scene"), elsewhere);

    // Each request fails the check named and every one after it.
    assertEquals(
        INVALID,
        error(answer(json("{\"compile\":1,\"region\":" + backwards + "}"), RetainedCompile.NONE)));
    assertEquals(finding("region"), error(answer(params(OTHER, backwards), RetainedCompile.NONE)));
    assertEquals(
        finding("no_design"), error(answer(params(COMPILE, REGION), RetainedCompile.NONE)));
    assertEquals(MODIFIED, error(answer(params(OTHER, REGION), compile())));
    assertEquals(finding("store_is_link"), error(answer(params(COMPILE, REGION), compile())));
    try (Stream<Path> walk = Files.walk(elsewhere)) {
      assertEquals(1, walk.count());
    }
  }

  @Test
  void aCompileThatBoundButDidNotLowerHasNoDesignAndIsRefusedAsNoDesign() throws Exception {
    assertEquals(finding("no_design"), error(answer(params(COMPILE, REGION), unlowered())));
    assertNothingWritten();
  }

  @Test
  void unknownLoweringIsModifiedAfterTheRegionCheck() throws Exception {
    var unknown = new RetainedCompile.Unknown(COMPILE, true, Map.of());
    String backwards = "{\"max\":[0,0,0],\"min\":[1,0,0]}";

    assertEquals(MODIFIED, error(answer(params(COMPILE, REGION), unknown)));
    assertEquals(MODIFIED, error(answer(params(OTHER, REGION), unknown)));
    assertEquals(finding("region"), error(answer(params(COMPILE, backwards), unknown)));
    assertNothingWritten();
  }

  @Test
  void aCompileWithNoDesignIsRefusedAsModifiedWhenItIsNotTheOneAskedFor() throws Exception {
    assertEquals(MODIFIED, error(answer(params(OTHER, REGION), unlowered())));
  }

  @Test
  void aCompileWithNoDesignIsRefusedBeforeTheStoreIsLookedAt() throws Exception {
    Path elsewhere = Files.createDirectories(site.resolve("elsewhere"));
    Files.createDirectories(site.resolve(".ae"));
    Files.createSymbolicLink(site.resolve(".ae/scene"), elsewhere);

    assertEquals(finding("no_design"), error(answer(params(COMPILE, REGION), unlowered())));
  }

  @Test
  void theDesignIsWorkedOutOnlyWhenARequestGetsPastTheChecksAndOnlyOnce() throws Exception {
    var calls = new AtomicInteger();
    var design =
        new LazyDesign(() -> {
          calls.incrementAndGet();
          return new DesignCells(List.of(stone(1, 1, 1, 1)));
        });
    var retained = new RetainedCompile.Bound(COMPILE, false, Map.of(), Optional.of(design));

    answer(params(OTHER, REGION), retained);
    answer(json("{\"compile\":\"" + COMPILE + "\"}"), retained);
    answer(params(COMPILE, "{\"max\":[0,0,0],\"min\":[1,0,0]}"), retained);
    assertEquals(0, calls.get());

    answer(params(COMPILE, REGION), retained);
    answer(params(COMPILE, "{\"max\":[6,5,5],\"min\":[0,0,0]}"), retained);
    assertEquals(1, calls.get());
  }

  @Test
  void theResultGivesTheCompilesIdentityStatusAndVersionsAsTheyAreHandedOver() throws Exception {
    var stale =
        new RetainedCompile.Bound(
            COMPILE,
            true,
            Map.of("site.ae", 7, "floor.ae", 3),
            Optional.of(LazyDesign.of(new DesignCells(List.of(stone(1, 1, 1, 1))))));

    var reply = assertInstanceOf(SceneReply.Result.class, answer(params(COMPILE, REGION), stale));
    var result = (JsonObject) reply.value();

    assertEquals(
        "{\"built\":true,\"compile\":\""
            + COMPILE
            + "\",\"path\":\""
            + path(result)
            + "\",\"runs\":1,\"stale\":true,\"versions\":{\"floor.ae\":3,\"site.ae\":7}}",
        new String(CanonicalJson.write(reply.value()), StandardCharsets.UTF_8));

    var fresh =
        assertInstanceOf(
            SceneReply.Result.class, answer(params(COMPILE, REGION), compile(stone(1, 1, 1, 1))));
    assertTrue(
        new String(CanonicalJson.write(fresh.value()), StandardCharsets.UTF_8)
            .contains("\"stale\":false"));
  }

  private static String path(JsonObject result) {
    return ((org.assemblyengine.canonical.json.JsonString) result.members().get("path")).value();
  }

  @Test
  void theFileHoldsTheBoxAndTheRunsInsideItCutToItAndIsNamedByTheDigestOfItsBytes()
      throws Exception {
    // Four runs: one inside, one cut at both ends, one in another row, one past the box in y.
    var design =
        compile(stone(1, 1, 1, 2), stone(-2, 2, 1, 20), stone(1, 3, 9, 1), stone(2, 9, 1, 1));
    String box = "{\"max\":[3,5,5],\"min\":[0,0,0]}";

    var reply = assertInstanceOf(SceneReply.Result.class, answer(params(COMPILE, box), design));

    String path = path((JsonObject) reply.value());
    byte[] file = Files.readAllBytes(site.resolve(path));
    assertEquals(".ae/scene/cells/" + Fingerprint.of(file).digits() + ".json", path);
    assertEquals(
        "{\"region\":{\"max\":[3,5,5],\"min\":[0,0,0]},\"runs\":["
            + "{\"block\":\"minecraft:stone\",\"held\":false,\"in_place\":false,\"length\":2,"
            + "\"owner\":\"floor\",\"properties\":{},\"role\":\"write\",\"x\":1,\"y\":1,\"z\":1},"
            + "{\"block\":\"minecraft:stone\",\"held\":false,\"in_place\":false,\"length\":4,"
            + "\"owner\":\"floor\",\"properties\":{},\"role\":\"write\",\"x\":0,\"y\":2,\"z\":1}]}",
        new String(file, StandardCharsets.UTF_8));
    assertTrue(
        new String(CanonicalJson.write(reply.value()), StandardCharsets.UTF_8)
            .contains("\"runs\":2"));
  }

  @Test
  void aSecondRequestWithTheSameBytesKeepsTheFileAndAnotherBoxMakesAnotherFile() throws Exception {
    var design = compile(stone(1, 1, 1, 1));

    var first = assertInstanceOf(SceneReply.Result.class, answer(params(COMPILE, REGION), design));
    var again = assertInstanceOf(SceneReply.Result.class, answer(params(COMPILE, REGION), design));
    var wider =
        assertInstanceOf(
            SceneReply.Result.class,
            answer(params(COMPILE, "{\"max\":[6,5,5],\"min\":[0,0,0]}"), design));

    assertTrue(
        new String(CanonicalJson.write(first.value()), StandardCharsets.UTF_8)
            .contains("\"built\":true"));
    assertTrue(
        new String(CanonicalJson.write(again.value()), StandardCharsets.UTF_8)
            .contains("\"built\":false"));
    assertEquals(path((JsonObject) first.value()), path((JsonObject) again.value()));
    assertFalse(path((JsonObject) first.value()).equals(path((JsonObject) wider.value())));
  }

  @Test
  void aDesignWithNoRunInTheBoxStillGivesAFileWithAnEmptyList() throws Exception {
    var reply =
        assertInstanceOf(SceneReply.Result.class, answer(params(COMPILE, REGION), compile()));

    byte[] file = Files.readAllBytes(site.resolve(path((JsonObject) reply.value())));
    assertEquals(
        "{\"region\":{\"max\":[5,5,5],\"min\":[0,0,0]},\"runs\":[]}",
        new String(file, StandardCharsets.UTF_8));
    assertTrue(
        new String(CanonicalJson.write(reply.value()), StandardCharsets.UTF_8)
            .contains("\"runs\":0"));
  }

  @Test
  void aConflictRunIsWrittenWithItsContenders() throws Exception {
    var conflict = new DesignCells.Conflict(2, 1, 1, 2, List.of("ash", "elm"));

    var reply =
        assertInstanceOf(
            SceneReply.Result.class, answer(params(COMPILE, REGION), compile(conflict)));

    byte[] file = Files.readAllBytes(site.resolve(path((JsonObject) reply.value())));
    assertEquals(
        "{\"region\":{\"max\":[5,5,5],\"min\":[0,0,0]},\"runs\":[{\"elements\":[\"ash\",\"elm\"],"
            + "\"length\":2,\"role\":\"conflict\",\"x\":2,\"y\":1,\"z\":1}]}",
        new String(file, StandardCharsets.UTF_8));
  }
}
