package org.assemblyengine.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that the engine keeps the last snapshot a scene request loaded, apart from the one an
/// editor compile keeps: a later request of the same unchanged file reuses it, whatever editor
/// compile ran between the two.
class EngineSceneTest {
  private static final Path SNAPSHOTS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs", "snapshots");
  private static final String SCENE =
      "17308509efb0907bd041c240b45fe42b080eff358c71dda3c7b924229d89d54c.json";
  private static final String EDITOR =
      "1456d8c7e261308e5bce817599e4075f942501ff5129a0cbf706160156b1b718.json";

  @TempDir Path site;

  private static JsonValue tiles() {
    String text =
        "{\"assets\":null,\"compile\":null,\"detail\":0,\"layers\":[\"world\"],"
            + "\"region\":{\"max\":[63,15,63],\"min\":[0,0,0]},\"registry\":null,"
            + "\"snapshot\":\"1730850\"}";
    return ((ReadResult.Accepted) CanonicalJson.readValue(text.getBytes(StandardCharsets.UTF_8)))
        .value();
  }

  @Test
  void aSceneRequestReusesTheSnapshotItLoadedLastAcrossAnEditorCompile() throws Exception {
    Path store = Files.createDirectories(site.resolve(".ae/snapshots"));
    Path scene = Files.copy(SNAPSHOTS.resolve(SCENE), store.resolve(SCENE));
    Files.copy(SNAPSHOTS.resolve(EDITOR), store.resolve(EDITOR));
    var engine = new Engine(site);
    assertInstanceOf(SceneReply.Result.class, engine.sceneTiles(tiles(), RetainedCompile.NONE));
    var editor = new EditorInputs(Optional.of(new DigestPrefix("1456d8c")), Optional.empty());
    engine.compileForEditor(editor, Map.of());

    // The same size and time, and bytes the reader refuses: only a load that was kept can answer.
    damageKeepingStamp(scene);
    SceneReply again = engine.sceneTiles(tiles(), RetainedCompile.NONE);

    assertInstanceOf(SceneReply.Result.class, again);
    assertInstanceOf(
        SceneReply.Refused.class,
        new Engine(site).sceneTiles(tiles(), RetainedCompile.NONE),
        "an engine that kept nothing reads the damaged file");
  }

  private static void damageKeepingStamp(Path file) throws IOException {
    FileTime time = Files.getLastModifiedTime(file);
    byte[] bytes = Files.readAllBytes(file);
    assertEquals('{', bytes[0]);
    bytes[0] = '[';
    Files.write(file, bytes);
    Files.setLastModifiedTime(file, time);
  }
}
