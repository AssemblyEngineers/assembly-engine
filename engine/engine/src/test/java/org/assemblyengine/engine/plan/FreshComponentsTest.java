package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.Planned;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.store.StoredNames;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that each load of the components is fresh: the plan of a site depends only on its inputs,
/// however many plans the same Java Virtual Machine made before. The component of the `fresh-load`
/// fixture lowers its first element to stone and every later one to dirt, counting in a static
/// field, so a plan that ran a lowerer an earlier plan had run would differ from that plan.
class FreshComponentsTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, -8, 0]
          max = [47, 15, 15]
        }
        uses = ["fixture.fresh"]
      }
      """;
  private static final String DESIGN =
      """
      pile heap {
        at = {
          min = [9, 0, 5]
          max = [9, 0, 5]
        }
      }
      """;

  @TempDir Path first;
  @TempDir Path second;

  // The second plan of the same inputs in one JVM has the first's bytes.
  @Test
  void twoLoadsInOneJvmGiveEqualPlanBytes() throws IOException {
    lay(first);
    lay(second);

    Path planOne = published(first);
    Path planTwo = published(second);

    SortedMap<String, byte[]> one = files(first.resolve(planOne));
    SortedMap<String, byte[]> two = files(second.resolve(planTwo));

    assertEquals(planOne, planTwo, "the plan directory, which is named by the plan id");
    assertEquals(one.keySet(), two.keySet(), "the files of the plan");
    one.forEach((name, bytes) -> assertArrayEquals(bytes, two.get(name), name));
    assertTrue(
        one.entrySet().stream()
            .filter(file -> file.getKey().startsWith("cells/"))
            .anyMatch(file -> text(file.getValue()).contains("minecraft:stone")),
        "the first element the lowerer lowers in a load is stone");
  }

  // A load of a site directory a load already read starts from nothing, so a cache of
  // loads by site path would plan the second time with the lowerer that ran the first time, and
  // write a plan of another id beside the first.
  @Test
  void twoLoadsOfOneSiteDirectoryGiveEqualPlanBytes() throws IOException {
    lay(first);

    Path planOne = published(first);
    SortedMap<String, byte[]> afterOne = files(first);

    Path planTwo = published(first);

    assertEquals(planOne, planTwo, "the plan directory, which is named by the plan id");

    SortedMap<String, byte[]> afterTwo = files(first);

    assertEquals(afterOne.keySet(), afterTwo.keySet(), "the files of the site");
    afterOne.forEach((name, bytes) -> assertArrayEquals(bytes, afterTwo.get(name), name));
  }

  @Test
  void reusingOneLoadRetainsTheComponentsStaticState() throws Exception {
    lay(first);
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(first)).value();
    var kind =
        loaded.registrations().stream()
            .filter(r -> r.name().equals("pile"))
            .findFirst()
            .orElseThrow();
    var point = new Position(9, 0, 5);
    var element =
        new Site.Extension(
            "heap",
            new Place.Position("heap.ae", 1, 6),
            "fixture.fresh",
            "pile",
            Map.of("at", new Site.MemberValue.BoxValue(new Box(point, point))),
            Map.of());
    var block = TestBlocks.ofRule(element, kind.members(), Map.of());

    var firstForm = (Form.Solid) kind.lower(block).getFirst();
    var secondForm = (Form.Solid) kind.lower(block).getFirst();

    assertEquals("minecraft:stone", firstForm.part().content().block());
    assertEquals("minecraft:dirt", secondForm.part().content().block());
  }

  @Test
  void aLoadKeepsTheJarBytesItUsedAfterTheFileChanges() throws IOException {
    lay(first);
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(first)).value();
    String path = loaded.jarBytes().keySet().iterator().next();
    byte[] original = Files.readAllBytes(first.resolve(path));

    Files.write(first.resolve(path), new byte[] {1});
    byte[] captured = loaded.jarBytes().get(path);
    assertArrayEquals(original, captured);
    captured[0] = 0;
    assertArrayEquals(original, loaded.jarBytes().get(path));
  }

  @Test
  void editorMetadataAndThePlanUseTheSameLoweringPass() throws IOException {
    lay(first);

    var result =
        new Planner(first, BUILD)
            .compileForEditor(
                stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());

    var element = (Lowered.Composed) result.lowered().orElseThrow().getFirst();
    assertEquals("minecraft:stone", element.cells().values().iterator().next().block());
    var plan = ((Outcome.Done<CompiledPlan>) result.outcome()).value().files();
    assertTrue(
        plan.files().entrySet().stream()
            .filter(file -> file.getKey().startsWith("cells/"))
            .anyMatch(file -> text(file.getValue()).contains("minecraft:stone")));
  }

  @Test
  void editorAndPlanCompileProduceTheSamePlanBytes() throws IOException {
    lay(first);
    var planner = new Planner(first, BUILD);
    var snapshot = stored(first, ".ae/snapshots");
    var registry = stored(first, ".ae/registry");

    var editor =
        (Outcome.Done<CompiledPlan>)
            planner.compileForEditor(snapshot, registry, Map.of()).outcome();
    var plan = (Outcome.Done<CompiledPlan>) planner.compile(snapshot, registry);
    var editorFiles = editor.value().files().files();
    var planFiles = plan.value().files().files();

    assertEquals(planFiles.keySet(), editorFiles.keySet());
    planFiles.forEach((name, bytes) -> assertArrayEquals(bytes, editorFiles.get(name), name));
  }

  @Test
  void editorKeepsLoweredCellsWhenTheIndexRefusesThePlan() throws IOException {
    lay(first);
    Files.createDirectories(first.resolve(".ae/index"));
    Files.writeString(first.resolve(".ae/index/pending.json"), "{}", StandardCharsets.UTF_8);

    var result =
        new Planner(first, BUILD)
            .compileForEditor(
                stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());

    assertEquals(
        "AE5003",
        ((Outcome.Refused<CompiledPlan>) result.outcome()).findings().getFirst().code().text());
    var element = (Lowered.Composed) result.lowered().orElseThrow().getFirst();
    assertEquals("minecraft:stone", element.cells().values().iterator().next().block());
  }

  @Test
  void editorResultKeepsTheSingleLoweringPassAfterAnIndexRefusal() throws IOException {
    lay(first);
    Files.createDirectories(first.resolve(".ae/index"));
    Files.writeString(first.resolve(".ae/index/pending.json"), "{}", StandardCharsets.UTF_8);
    var planner = new Planner(first, BUILD);

    var result =
        planner.editor(stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());
    var again =
        planner.editor(stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());

    assertEquals("AE5003", result.findings().getFirst().finding().code().text());
    var element = result.bound().orElseThrow().elements().getFirst();
    assertEquals("heap", element.name());
    assertEquals("minecraft:stone", element.cells().orElseThrow().getFirst().block().orElseThrow());
    assertEquals(element.cells(), again.bound().orElseThrow().elements().getFirst().cells());
  }

  @Test
  void oneEngineStartsFreshComponentsForEachEditorCompile() throws IOException {
    lay(first);
    var engine = new Engine(first);
    var snapshot = stored(first, ".ae/snapshots");
    var registry = stored(first, ".ae/registry");

    var firstResult =
        engine.compileForEditor(
            new EditorInputs(java.util.Optional.of(snapshot), java.util.Optional.of(registry)),
            Map.of());
    var secondResult =
        engine.compileForEditor(
            new EditorInputs(java.util.Optional.of(snapshot), java.util.Optional.of(registry)),
            Map.of());
    var firstCells = firstResult.bound().orElseThrow().elements().getFirst().cells();
    var secondCells = secondResult.bound().orElseThrow().elements().getFirst().cells();

    assertEquals("minecraft:stone", firstCells.orElseThrow().getFirst().block().orElseThrow());
    assertEquals(firstCells, secondCells);
    assertEquals(firstResult.findings(), secondResult.findings());
    Path plan = published(first);
    assertTrue(
        files(first.resolve(plan)).entrySet().stream()
            .filter(file -> file.getKey().startsWith("cells/"))
            .anyMatch(file -> text(file.getValue()).contains("minecraft:stone")));
  }

  @Test
  void aSupersededCompileRetainsItsGenerationUntilLoweringReturns() throws Exception {
    lay(first);
    byte[] archive;
    try (var input = getClass().getResourceAsStream("/generations/barrier.jar")) {
      archive = input.readAllBytes();
    }
    String digest = Fingerprint.of(archive).text().substring(7);
    Path jar = first.resolve(".ae/components/" + digest + ".jar");
    Files.write(jar, archive);
    Files.writeString(
        first.resolve("ae.lock"),
        "{\"components\":{\"fixture.barrier\":\"sha256:" + digest + "\"},\"libraries\":{}}");
    Files.writeString(first.resolve("site.ae"), SITE.replace("fixture.fresh", "fixture.barrier"));

    var engine = new Engine(first);
    var snapshot = stored(first, ".ae/snapshots");
    var registry = stored(first, ".ae/registry");
    var result = new AtomicReference<EditorResult>();
    var failure = new AtomicReference<EngineIoException>();
    Thread worker =
        Thread.ofPlatform()
            .daemon()
            .unstarted(() -> {
              try {
                result.set(
                    engine.compileForEditor(
                        new EditorInputs(
                            java.util.Optional.of(snapshot), java.util.Optional.of(registry)),
                        Map.of()));
              } catch (EngineIoException error) {
                failure.set(error);
              }
            });
    try {
      worker.start();
      for (int attempts = 0; attempts < 500 && !waitingInLowerer(worker); attempts++) {
        Thread.sleep(10);
      }
      assertTrue(waitingInLowerer(worker), "the compile did not reach the lowerer");
      Files.write(jar, new byte[] {1});
      var newer =
          engine.compileForEditor(
              new EditorInputs(java.util.Optional.of(snapshot), java.util.Optional.of(registry)),
              Map.of());
      assertFalse(newer.findings().isEmpty());
      assertEquals(2, generationCount(engine));
      worker.interrupt();
    } finally {
      worker.join(10_000);
      assertFalse(worker.isAlive(), "the compile did not exit after the barrier opened");
    }
    assertNull(failure.get());
    assertEquals(
        "minecraft:stone",
        result
            .get()
            .bound()
            .orElseThrow()
            .elements()
            .getFirst()
            .cells()
            .orElseThrow()
            .getFirst()
            .block()
            .orElseThrow());
    assertEquals(1, generationCount(engine));
    var afterRelease =
        engine.compileForEditor(
            new EditorInputs(java.util.Optional.of(snapshot), java.util.Optional.of(registry)),
            Map.of());
    assertFalse(afterRelease.findings().isEmpty());
    assertEquals(1, generationCount(engine));
  }

  // Whether the barrier component's lowerer is waiting to be interrupted.
  private static boolean waitingInLowerer(Thread worker) {
    return worker.getState() == Thread.State.WAITING
        && java.util.Arrays.stream(worker.getStackTrace())
            .anyMatch(frame -> frame.getClassName().equals("fixture.barrier.Barrier$Pile"));
  }

  private static int generationCount(Engine engine) throws ReflectiveOperationException {
    Field sessionField = Engine.class.getDeclaredField("editorComponents");
    sessionField.setAccessible(true);
    Object session = sessionField.get(engine);
    Field generations = ComponentRegistry.Session.class.getDeclaredField("generations");
    generations.setAccessible(true);
    return ((Map<?, ?>) generations.get(session)).size();
  }

  @Test
  void editorResultRetainsRegistryEvidenceWhenAJarIsChangedOrDeleted() throws IOException {
    lay(first);
    String path =
        ((Outcome.Done<Loaded>) ComponentRegistry.load(first))
            .value()
            .jarBytes()
            .keySet()
            .iterator()
            .next();
    byte[] changed = "changed".getBytes(StandardCharsets.UTF_8);
    Files.write(first.resolve(path), changed);
    var planner = new Planner(first, BUILD);

    var mismatch =
        planner.editor(stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());
    Files.delete(first.resolve(path));
    var missing =
        planner.editor(stored(first, ".ae/snapshots"), stored(first, ".ae/registry"), Map.of());

    assertTrue(mismatch.bound().isEmpty());
    assertEquals(
        Fingerprint.of(changed).text().substring(7),
        mismatch.registryInputs().stream()
            .filter(input -> input.kind().equals("jar") && input.path().equals(path))
            .findFirst()
            .orElseThrow()
            .digest()
            .orElseThrow());
    assertTrue(
        missing.registryInputs().stream()
            .anyMatch(input ->
                input.kind().equals("jar")
                    && input.path().equals(path)
                    && input.digest().isEmpty()));
  }

  // Lays out a site that locks the `fresh-load` component with the stored files to plan against.
  private static void lay(Path site) throws IOException {
    Path fresh = FIXTURES.resolve("components").resolve("fresh-load");
    Path lowering = FIXTURES.resolve("lowering").resolve("base").resolve("site").resolve(".ae");

    copy(fresh.resolve("ae.lock"), site.resolve("ae.lock"));
    Files.writeString(site.resolve("site.ae"), SITE, StandardCharsets.UTF_8);
    Files.writeString(site.resolve("heap.ae"), DESIGN, StandardCharsets.UTF_8);
    copyDirectory(fresh.resolve(".ae").resolve("components"), site.resolve(".ae/components"));
    copyDirectory(lowering.resolve("snapshots"), site.resolve(".ae/snapshots"));
    copyDirectory(lowering.resolve("registry"), site.resolve(".ae/registry"));
  }

  // Plans the site with a new planner and gives the plan directory.
  private static Path published(Path site) throws IOException {
    var planner = new Planner(site, BUILD);
    Outcome<Planned> outcome =
        planner.plan(stored(site, ".ae/snapshots"), stored(site, ".ae/registry"));

    var published = ((Outcome.Done<Planned>) outcome).value();
    assertEquals(List.of(), published.findings());

    return Path.of(published.path());
  }

  private static DigestPrefix stored(Path site, String directory) throws IOException {
    return StoredNames.selector(site.resolve(directory));
  }

  private static void copyDirectory(Path from, Path to) throws IOException {
    try (Stream<Path> entries = Files.list(from)) {
      for (Path entry : entries.toList()) {
        copy(entry, to.resolve(entry.getFileName().toString()));
      }
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    Files.createDirectories(to.getParent());
    Files.write(to, Files.readAllBytes(from));
  }

  private static SortedMap<String, byte[]> files(Path directory) throws IOException {
    var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(
            directory.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }

    return files;
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }
}
