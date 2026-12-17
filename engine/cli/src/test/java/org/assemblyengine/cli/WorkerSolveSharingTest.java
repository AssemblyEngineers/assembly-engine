package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that validating a captured solve decodes its snapshot once for the recipe, the world check
/// and the solver's world together.
class WorkerSolveSharingTest {
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final int CHUNKS = 64;
  private static final int CELLS = 16 * 16 * 16;

  @TempDir Path site;

  @Test
  void validatingACaptureCostsLessThanReadingItsBindingAlone() throws Exception {
    JsonObject checkpoint = checkpoint();
    var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    assertTrue(memory.isThreadAllocatedMemoryEnabled());
    ToolBinding.read(checkpoint);
    WorkerSolve.validate(checkpoint);

    // Reading the binding alone decodes the snapshot twice, for the recipe and the world check.
    // Validation also prepares the solver's world from the same files; sharing one decode makes
    // the whole of it cost less than those two decodes.
    long before = memory.getCurrentThreadAllocatedBytes();
    ToolBinding.read(checkpoint);
    long reading = memory.getCurrentThreadAllocatedBytes() - before;
    before = memory.getCurrentThreadAllocatedBytes();
    var capture = WorkerSolve.validate(checkpoint);
    long validating = memory.getCurrentThreadAllocatedBytes() - before;

    assertTrue(capture.isPresent());
    assertTrue(
        validating < reading,
        () -> validating + " bytes to validate, " + reading + " to read the binding");
  }

  /// A site whose design binds to a large stored snapshot, captured as the editor captures it.
  private JsonObject checkpoint() throws Exception {
    var mapping =
        new TreeMap<>(WorkerListFixtures.install(site, WorkerListFixtures.Variant.ACCEPTANCE));
    mapping.remove("fixture.roads");
    var components = new TreeMap<String, JsonValue>();
    mapping.forEach((key, value) -> components.put(key, new JsonString(value)));
    Files.write(
        site.resolve("ae.lock"),
        CanonicalJson.write(
            new JsonObject(
                Map.of(
                    "components",
                    new JsonObject(components),
                    "libraries",
                    new JsonObject(Map.of())))));
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [\"fixture.transport\"] }");
    Files.writeString(site.resolve("track.ae"), "transport rail { width = 7 }\n");
    Files.createDirectories(site.resolve("data"));

    byte[] snapshot = singleRuns().getBytes(StandardCharsets.UTF_8);
    String digest = Fingerprint.of(snapshot).digits();
    Files.write(
        Files.createDirectories(site.resolve(".ae/snapshots")).resolve(digest + ".json"), snapshot);
    Files.copy(
        Path.of(
            System.getProperty("assembly.fixtureRoot"),
            "snapshot-store",
            "registry-vanilla-physics",
            ".ae",
            "registry",
            REGISTRY + ".json"),
        Files.createDirectories(site.resolve(".ae/registry")).resolve(REGISTRY + ".json"));
    return WorkerListFixtures.checkpoint(
        site,
        new EditorInputs(
            Optional.of(new DigestPrefix(digest)), Optional.of(new DigestPrefix(REGISTRY))));
  }

  /// A row of `ok` chunks whose every cell is a run of its own, alternating two blocks.
  private static String singleRuns() {
    var file = new StringBuilder("{\"box\":{\"count_x\":");
    file.append(CHUNKS).append(",\"count_z\":1,\"cx\":0,\"cz\":0},\"chunks\":[");
    for (int x = 0; x < CHUNKS; x++) {
      file.append(x == 0 ? "" : ",").append("{\"chunk\":[").append(x).append(",0],");
      file.append("\"palette\":[{\"block\":\"minecraft:air\",\"properties\":{}},");
      file.append("{\"block\":\"minecraft:stone\",\"properties\":{}}],\"runs\":[");
      for (int cell = 0; cell < CELLS; cell++) {
        file.append(cell == 0 ? "" : ",").append(cell % 2).append(",1");
      }
      file.append("],\"status\":\"ok\"}");
    }
    return file.append(
            "],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":7}")
        .toString();
  }
}
