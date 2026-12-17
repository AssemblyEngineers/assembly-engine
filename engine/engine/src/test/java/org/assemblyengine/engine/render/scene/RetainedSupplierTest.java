package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The retained compile is read only at the design availability check.
class RetainedSupplierTest {
  private static final Path INPUTS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs");
  private static final String SNAPSHOT =
      "17308509efb0907bd041c240b45fe42b080eff358c71dda3c7b924229d89d54c.json";
  private static final String REGION = "{\"max\":[63,15,63],\"min\":[0,0,0]}";
  private static final String COMPILE = "0123456789abcdef".repeat(4);

  @TempDir Path site;

  private static JsonValue json(String text) {
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  private static JsonValue tiles(String layers, String compile, String region, String snapshot) {
    return json(
        "{\"assets\":\"assets.zip\",\"compile\":"
            + compile
            + ",\"detail\":0,\"layers\":"
            + layers
            + ",\"region\":"
            + region
            + ",\"registry\":null,\"snapshot\":\""
            + snapshot
            + "\"}");
  }

  @Test
  void worldOnlyAndEarlierRefusalsDoNotReadTheRetainedCompile() throws Exception {
    Files.copy(INPUTS.resolve("assets.zip"), site.resolve("assets.zip"));
    Path snapshots = Files.createDirectories(site.resolve(".ae/snapshots"));
    Files.copy(INPUTS.resolve("snapshots").resolve(SNAPSHOT), snapshots.resolve(SNAPSHOT));
    var calls = new AtomicInteger();
    Supplier<RetainedCompile> retained =
        () -> {
          calls.incrementAndGet();
          return RetainedCompile.NONE;
        };
    var engine = new Engine(site);

    assertInstanceOf(
        SceneReply.Result.class,
        engine.sceneTiles(tiles("[\"world\"]", "null", REGION, "1730850"), retained));
    assertInstanceOf(
        SceneReply.Refused.class,
        engine.sceneTiles(
            tiles("[\"design\"]", "\"" + COMPILE + "\"", REGION, "ffffffff"), retained));
    assertInstanceOf(
        SceneReply.Refused.class,
        engine.designCells(
            json("{\"compile\":\"" + COMPILE + "\",\"region\":{\"min\":[1,0,0],\"max\":[0,0,0]}}"),
            retained));
    assertEquals(0, calls.get());

    assertInstanceOf(
        SceneReply.Refused.class,
        engine.designCells(
            json("{\"compile\":\"" + COMPILE + "\",\"region\":" + REGION + "}"), retained));
    assertEquals(1, calls.get());
    assertInstanceOf(
        SceneReply.Refused.class,
        engine.sceneTiles(
            tiles("[\"design\"]", "\"" + COMPILE + "\"", REGION, "1730850"), retained));
    assertEquals(2, calls.get());
  }
}
