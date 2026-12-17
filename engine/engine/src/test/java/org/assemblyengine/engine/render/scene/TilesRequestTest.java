package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.LazyDesign;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.store.SnapshotStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what `ae/scene/tiles` does that the fixture cases cannot show: a file at a tile's name is
/// kept and its count, of one digit or of seven, read from its start without building the tile
/// again, a file there that does not start as a tile ends the request as an I/O failure naming it,
/// and a link there is built over and not followed; a selector that is no digest prefix names no
/// stored file; tiles are counted over both axes of a region; a compile that bound but did not
/// lower has no design layer; an archive path the file system cannot name has no file; parameters
/// of another shape are invalid; and an interrupt between tiles ends the request with no tile and
/// no scratch file.
class TilesRequestTest {
  private static final Path INPUTS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs");
  private static final String SNAPSHOT =
      "17308509efb0907bd041c240b45fe42b080eff358c71dda3c7b924229d89d54c.json";
  private static final String COMPILE = "0123456789abcdef".repeat(4);
  private static final String OTHER = "fedcba9876543210".repeat(4);
  private static final String REGION = "{\"max\":[63,15,63],\"min\":[0,0,0]}";
  private static final String TWO_TILES = "{\"max\":[127,15,63],\"min\":[0,0,0]}";

  @TempDir Path site;

  @BeforeEach
  void layTheSite() throws IOException {
    Files.copy(INPUTS.resolve("assets.zip"), site.resolve("assets.zip"));
    Path store = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(INPUTS.resolve("snapshots").resolve(SNAPSHOT), store.resolve(SNAPSHOT));
  }

  private static JsonValue json(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static JsonValue params(String layers, String compile, String region, String selector) {
    return json(
        "{\"assets\":\"assets.zip\",\"compile\":"
            + compile
            + ",\"detail\":0,\"layers\":"
            + layers
            + ",\"region\":"
            + region
            + ",\"registry\":null,\"snapshot\":\""
            + selector
            + "\"}");
  }

  private static JsonValue world(String region) {
    return params("[\"world\"]", "null", region, "1730850");
  }

  private SceneReply answer(JsonValue params, RetainedCompile retained) throws Exception {
    return new TilesRequest(site, new SnapshotStore(site)).answer(params, retained);
  }

  private static String text(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  /// The tile entries of a result.
  private static List<JsonValue> tiles(SceneReply reply) {
    var result = (JsonObject) assertInstanceOf(SceneReply.Result.class, reply).value();
    return ((JsonArray) result.members().get("tiles")).elements();
  }

  private static String member(JsonValue entry, String name) {
    return text(((JsonObject) entry).members().get(name));
  }

  private static String path(JsonValue entry) {
    return ((JsonString) ((JsonObject) entry).members().get("path")).value();
  }

  /// The error of a refusal as canonical JSON text.
  private static String error(SceneReply reply) {
    return text(assertInstanceOf(SceneReply.Refused.class, reply).error());
  }

  private static String finding(String code, String cause, String message, String name) {
    return "{\"code\":-32602,\"data\":{\"finding\":{\"cause\":\""
        + cause
        + "\",\"code\":\""
        + code
        + "\",\"message\":\""
        + message
        + "\",\"name\":\""
        + name
        + "\"}},\"message\":\"Invalid params\"}";
  }

  private static String noDesign() {
    return finding(
        "AE7006",
        "no_design",
        "The scene request ae/scene/tiles cannot be answered: no_design.",
        "ae/scene/tiles");
  }

  /// The files under `.ae/scene/`, a scratch file among them, as paths relative to the store.
  private List<String> sceneFiles() throws IOException {
    Path scene = site.resolve(".ae/scene");
    if (!Files.exists(scene)) {
      return List.of();
    }
    try (Stream<Path> walk = Files.walk(scene)) {
      return walk.filter(Files::isRegularFile)
          .map(file -> scene.relativize(file).toString())
          .sorted()
          .toList();
    }
  }

  @Test
  void aTileAtItsNameIsKeptAndItsCountReadFromItsStartWithoutBuildingIt() throws Exception {
    String tile = path(tiles(answer(world(REGION), RetainedCompile.NONE)).getFirst());
    String built = Files.readString(site.resolve(tile), StandardCharsets.UTF_8);

    // Starts that say 5 quads and the most a tile holds, neither of which the tile built from the
    // snapshot holds, after the archive's fingerprint, and a body that is no tile at all.
    for (String count : List.of("5", "1048576")) {
      byte[] kept =
          (built.replaceFirst("\"count\":[0-9]+", "\"count\":" + count)
                  + " ".repeat(TileFile.START))
              .substring(0, TileFile.START)
              .getBytes(StandardCharsets.UTF_8);
      Files.write(site.resolve(tile), kept);

      JsonValue entry = tiles(answer(world(REGION), RetainedCompile.NONE)).getFirst();

      assertEquals("false", member(entry, "built"));
      assertEquals(count, member(entry, "quads"));
      assertArrayEquals(kept, Files.readAllBytes(site.resolve(tile)));
    }
  }

  @Test
  void aLinkAtATilesNameIsBuiltOverAndNothingIsReadOrWrittenThroughIt() throws Exception {
    String tile = path(tiles(answer(world(REGION), RetainedCompile.NONE)).getFirst());
    byte[] built = Files.readAllBytes(site.resolve(tile));
    // A file elsewhere that starts as a tile does, which a request that followed the link would
    // keep and count.
    Path elsewhere = site.resolve("elsewhere.json");
    Files.write(elsewhere, built);
    Files.delete(site.resolve(tile));
    Files.createSymbolicLink(site.resolve(tile), elsewhere);

    JsonValue entry = tiles(answer(world(REGION), RetainedCompile.NONE)).getFirst();

    assertEquals("true", member(entry, "built"));
    assertFalse(Files.isSymbolicLink(site.resolve(tile)));
    assertArrayEquals(built, Files.readAllBytes(site.resolve(tile)));
    assertArrayEquals(built, Files.readAllBytes(elsewhere));
  }

  @Test
  void aFileAtATilesNameThatDoesNotStartAsATileIsAnIoFailureNamingItAndIsKept() throws Exception {
    String tile = path(tiles(answer(world(REGION), RetainedCompile.NONE)).getFirst());
    Files.writeString(site.resolve(tile), "{}", StandardCharsets.UTF_8);

    var failure =
        assertThrows(EngineIoException.class, () -> answer(world(REGION), RetainedCompile.NONE));

    assertEquals(tile, failure.path());
    assertEquals("{}", Files.readString(site.resolve(tile), StandardCharsets.UTF_8));
  }

  @Test
  void aSelectorThatIsNoDigestPrefixNamesNoStoredFile() throws Exception {
    for (String selector : List.of("", "sha256:", "xyz", "1730850G", "17308509E")) {
      String expected =
          finding(
              "AE8003",
              "unknown",
              "The stored file " + selector + " cannot be used: unknown.",
              selector);

      SceneReply reply =
          answer(params("[\"world\"]", "null", REGION, selector), RetainedCompile.NONE);

      assertEquals(expected, error(reply), selector);
    }
    assertEquals(List.of(), sceneFiles());
  }

  @Test
  void aCompileThatBoundButDidNotLowerHasNoDesignLayerUnlessItIsNotTheRetainedOne()
      throws Exception {
    var unlowered = new RetainedCompile.Bound(COMPILE, false, Map.of(), Optional.empty());
    String asked = "\"" + COMPILE + "\"";
    String other = "\"" + OTHER + "\"";

    SceneReply same = answer(params("[\"design\"]", asked, REGION, "1730850"), unlowered);
    SceneReply modified = answer(params("[\"design\"]", other, REGION, "1730850"), unlowered);

    assertEquals(noDesign(), error(same));
    assertEquals("{\"code\":-32801,\"message\":\"Content modified\"}", error(modified));
    assertEquals(List.of(), sceneFiles());
  }

  @Test
  void unknownLoweringIsModifiedAfterSnapshotAndAssetChecks() throws Exception {
    var unknown = new RetainedCompile.Unknown(COMPILE, false, Map.of());
    String asked = "\"" + COMPILE + "\"";
    String other = "\"" + OTHER + "\"";
    String modified = "{\"code\":-32801,\"message\":\"Content modified\"}";
    JsonValue missingSnapshot = params("[\"design\"]", asked, REGION, "missing");
    JsonValue missingAssets =
        json(
            "{\"assets\":\"missing.zip\",\"compile\":"
                + asked
                + ",\"detail\":0,\"layers\":[\"design\"],\"region\":"
                + REGION
                + ",\"registry\":null,\"snapshot\":\"1730850\"}");

    assertEquals(
        modified, error(answer(params("[\"design\"]", asked, REGION, "1730850"), unknown)));
    assertEquals(
        modified, error(answer(params("[\"design\"]", other, REGION, "1730850"), unknown)));
    assertEquals(
        finding("AE8003", "unknown", "The stored file missing cannot be used: unknown.", "missing"),
        error(answer(missingSnapshot, unknown)));
    assertTrue(error(answer(missingAssets, unknown)).contains("\"code\":\"AE7003\""));
    assertEquals(List.of(), sceneFiles());
  }

  @Test
  void worldOnlyTilesIgnoreUnknownAndUnloweredDesign() throws Exception {
    var unknown = new RetainedCompile.Unknown(COMPILE, false, Map.of());
    var unlowered = new RetainedCompile.Bound(COMPILE, false, Map.of(), Optional.empty());

    JsonValue request = params("[\"world\"]", "\"" + COMPILE + "\"", REGION, "1730850");
    assertEquals(1, tiles(answer(request, unknown)).size());
    assertEquals(1, tiles(answer(request, unlowered)).size());
  }

  @Test
  void aRegionOfMoreThanTheMostTilesAlongOneAxisAloneIsRefused() throws Exception {
    // Tiles 0 to 25 along one axis and one tile along the other: 26 tiles of 64 columns.
    String alongZ = "{\"max\":[63,0,1663],\"min\":[0,0,0]}";
    String alongX = "{\"max\":[1663,0,63],\"min\":[0,0,0]}";
    String expected =
        finding(
            "AE7006",
            "too_many_tiles",
            "The scene request ae/scene/tiles cannot be answered: too_many_tiles.",
            "ae/scene/tiles");

    for (String region : List.of(alongZ, alongX)) {
      assertEquals(expected, error(answer(world(region), RetainedCompile.NONE)), region);
    }
    assertEquals(List.of(), sceneFiles());
  }

  @Test
  void anArchivePathTheFileSystemCannotNameHasNoFile() throws Exception {
    JsonValue params =
        json(
            "{\"assets\":\"a\\u0000b.zip\",\"compile\":null,\"detail\":0,\"layers\":[\"world\"],"
                + "\"region\":"
                + REGION
                + ",\"registry\":null,\"snapshot\":\"1730850\"}");

    SceneReply reply = answer(params, RetainedCompile.NONE);

    var finding =
        (JsonObject)
            ((JsonObject)
                    ((JsonObject) assertInstanceOf(SceneReply.Refused.class, reply).error())
                        .members()
                        .get("data"))
                .members()
                .get("finding");
    assertEquals("\"AE7003\"", text(finding.members().get("code")));
    assertEquals("\"missing\"", text(finding.members().get("cause")));
  }

  @Test
  void parametersOfAnotherShapeThanTheRequestsAreInvalid() throws Exception {
    String invalid = "{\"code\":-32602,\"message\":\"Invalid params\"}";
    String rest = ",\"detail\":0,\"layers\":[\"world\"],\"region\":" + REGION;
    String snapshot = ",\"registry\":null,\"snapshot\":\"1730850\"";
    // A member renamed, a compile that is no identity, an archive that is no text, a layer that is
    // no text, a registry that is missing or neither text nor null, and a member more than the
    // seven.
    List<String> broken =
        List.of(
            "{\"asset\":null,\"compile\":null" + rest + snapshot + "}",
            "{\"assets\":null,\"compile\":\"abc\"" + rest + snapshot + "}",
            "{\"assets\":7,\"compile\":null" + rest + snapshot + "}",
            "{\"assets\":null,\"compile\":null,\"detail\":0,\"layers\":[\"world\",1],\"region\":"
                + REGION
                + snapshot
                + "}",
            "{\"assets\":null,\"compile\":null" + rest + ",\"snapshot\":\"1730850\"}",
            "{\"assets\":null,\"compile\":null"
                + rest
                + ",\"registry\":5,\"snapshot\":\"1730850\"}",
            "{\"assets\":null,\"compile\":null,\"extra\":1" + rest + snapshot + "}");

    for (String params : broken) {
      assertEquals(invalid, error(answer(json(params), RetainedCompile.NONE)), params);
    }
  }

  @Test
  void anInterruptBetweenTilesEndsTheRequestWithNoTileAndNoScratchFile() throws Exception {
    // The design cells are worked out before the first tile, and the interrupt they leave is what
    // a cancel from another thread would leave between two tiles.
    var design =
        new LazyDesign(() -> {
          Thread.currentThread().interrupt();
          return new DesignCells(List.of());
        });
    var retained = new RetainedCompile.Bound(COMPILE, false, Map.of(), Optional.of(design));

    assertThrows(
        InterruptedException.class,
        () ->
            answer(params("[\"design\"]", "\"" + COMPILE + "\"", TWO_TILES, "1730850"), retained));

    assertFalse(Thread.interrupted(), "the interrupt is taken by the cancel");
    assertEquals(List.of(), sceneFiles());
    assertTrue(Files.isDirectory(site.resolve(".ae/snapshots")));
  }
}
