package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.serve.Delivery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The worker retains the registered part instances for calls after discovery.
class WorkerListsTest {
  @TempDir Path site;

  @Test
  void discoveryAndLaterCallsShareOneCatalog() throws Exception {
    var installed = WorkerListFixtures.install(site);
    var mapping =
        Map.of(
            "fixture.transport", installed.get("fixture.transport"),
            "fixture.infrastructure", installed.get("fixture.infrastructure"),
            "fixture.earthworks", installed.get("fixture.earthworks"));
    var load = new Delivery.Load(mapping, List.of("fixture.transport"), java.util.List.of());
    var lists = new WorkerLists(site);

    assertTrue(!lists.entries(load, "tools").elements().isEmpty());
    var first = lists.catalog(load).orElseThrow();
    var second = lists.catalog(load).orElseThrow();
    assertSame(first, second);
    assertSame(first.tools().getFirst(), second.tools().getFirst());
  }

  @Test
  void capturedCatalogSurvivesChangedJarPaths() throws Exception {
    var mapping = new TreeMap<>(WorkerListFixtures.install(site));
    mapping.remove("fixture.roads");
    String entries =
        mapping.entrySet().stream()
            .map(entry -> "\"" + entry.getKey() + "\":\"" + entry.getValue() + "\"")
            .collect(Collectors.joining(","));
    Files.writeString(
        site.resolve("ae.lock"), "{\"components\":{" + entries + "},\"libraries\":{}}");
    Files.writeString(
        site.resolve("site.ae"),
        "site town { language = 1 dimension = \"minecraft:overworld\" bounds = { min = [0, 0, 0] max = [9, 9, 9] } }");
    var metadata =
        new Engine(site).compileForEditor(EditorInputs.NONE, Map.of()).metadata().orElseThrow();
    byte[] lock = Files.readAllBytes(site.resolve("ae.lock"));
    var jars = new TreeMap<String, EditorResult.Source>();
    for (String fingerprint : mapping.values()) {
      String path = ".ae/components/" + fingerprint.substring("sha256:".length()) + ".jar";
      jars.put(path, new EditorResult.Source(Files.readAllBytes(site.resolve(path))));
      Files.write(site.resolve(path), new byte[] {0});
    }
    var load =
        new EditorResult.RegisteredLoad(
            mapping, List.of(), Optional.of(lock), Optional.of(jars), Optional.of(Map.of()));
    var lists = new WorkerLists(site);

    var catalog = lists.capturedCatalog(load, metadata).orElseThrow();
    assertTrue(!catalog.tools().isEmpty());
    assertTrue(lists.catalog(new Delivery.Load(mapping, List.of(), java.util.List.of())).isEmpty());
    assertTrue(!catalog.tools().isEmpty());
    jars.remove(jars.firstKey());
    assertTrue(
        lists
            .capturedCatalog(
                new EditorResult.RegisteredLoad(
                    mapping,
                    List.of(),
                    Optional.of(lock),
                    Optional.of(jars),
                    Optional.of(Map.of())),
                metadata)
            .isEmpty());
  }

  @Test
  void solvePreparationRefusesIncompleteCheckpoint() throws Exception {
    assertTrue(
        WorkerSolve.prepare(new JsonObject(Map.of()), "target", new Name("route")).isEmpty());
  }
}
