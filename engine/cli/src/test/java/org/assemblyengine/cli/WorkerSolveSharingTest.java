package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.serve.ToolBinding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that validating a captured solve shares one decoded snapshot between the recipe, the world
/// check and the solver's world.
class WorkerSolveSharingTest {
  private static final String REGISTRY =
      "505d56eea4246a5ab8b6fb623310d59831a0f8549a4e77ba69b3b663aab5e977";
  private static final int CHUNKS = 64;
  private static final int CELLS = 16 * 16 * 16;

  @TempDir Path site;

  @Test
  void validatingACaptureDecodesItsSnapshotNoMoreThanReadingItsBindingDoes() throws Exception {
    JsonObject checkpoint = checkpoint();
    var memory = (ThreadMXBean) ManagementFactory.getThreadMXBean();
    assertTrue(memory.isThreadAllocatedMemoryEnabled());
    ToolBinding.read(checkpoint);
    WorkerSolve.validate(checkpoint);

    // The same terrain at another tick is a snapshot this process has not decoded.
    byte[] unread = singleRuns(8).getBytes(StandardCharsets.UTF_8);
    String name = Fingerprint.of(unread).digits() + ".json";
    long before = memory.getCurrentThreadAllocatedBytes();
    assertInstanceOf(Reading.Accepted.class, StoreReader.readSnapshot(name, unread));
    long decoding = memory.getCurrentThreadAllocatedBytes() - before;
    before = memory.getCurrentThreadAllocatedBytes();
    Engine.sharingDecodedSnapshots(() -> ToolBinding.read(checkpoint));
    long reading = memory.getCurrentThreadAllocatedBytes() - before;

    // Validation itself has to keep the snapshot from one read to the next. Without collections,
    // the process could still find what a read left behind.
    var collecting = new AtomicBoolean(true);
    Thread collector =
        Thread.ofPlatform()
            .daemon()
            .start(() -> {
              while (collecting.get()) {
                System.gc();
                // Leaves the validation time to run between two collections.
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
              }
            });
    before = memory.getCurrentThreadAllocatedBytes();
    var capture = WorkerSolve.validate(checkpoint);
    long validating = memory.getCurrentThreadAllocatedBytes() - before;
    collecting.set(false);
    collector.join();

    // Validation reads the binding and prepares the solver's world from the same files, and the
    // world adds less than one decode.
    assertTrue(capture.isPresent());
    assertTrue(
        validating < reading + decoding && reading < 2 * decoding,
        () ->
            "%d bytes to validate, %d to read the binding, %d to decode the snapshot"
                .formatted(validating, reading, decoding));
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

    byte[] snapshot = singleRuns(7).getBytes(StandardCharsets.UTF_8);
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
  private static String singleRuns(int tick) {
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
            "],\"dimension\":\"minecraft:overworld\",\"height\":16,\"min_y\":0,\"tick\":")
        .append(tick)
        .append('}')
        .toString();
  }
}
