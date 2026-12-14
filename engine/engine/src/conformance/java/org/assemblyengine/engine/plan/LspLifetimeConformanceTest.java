package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.HeldLoad;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Executes the component lifetime traces against real captures and editor compiles.
class LspLifetimeConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final String SITE =
      """
      site yard {
        language = 1
        dimension = "minecraft:overworld"
        bounds = { min = [0, -8, 0] max = [47, 15, 15] }
        uses = ["COMPONENT"]
      }
      """;
  private static final String DESIGN =
      """
      pile heap {
        at = { min = [9, 0, 5] max = [9, 0, 5] }
      }
      """;

  @TempDir Path temporary;

  @TestFactory
  Stream<DynamicTest> traces() throws IOException {
    List<Path> files;
    try (var entries = Files.list(FIXTURES.resolve("lsp-lifetime"))) {
      files = entries.sorted().toList();
    }
    assertFalse(files.isEmpty(), "the lifetime fixtures are empty");
    return files.stream()
        .map(file ->
            dynamicTest(
                file.getFileName().toString(),
                () -> {
                  Path site =
                      Files.createDirectory(temporary.resolve(file.getFileName().toString()));
                  run(file, site);
                }));
  }

  /// Applies every event and checks the actual retained generations after each one.
  private static void run(Path file, Path site) throws Exception {
    var trace =
        (JsonObject)
            ((ReadResult.Accepted) CanonicalJson.readValue(Files.readAllBytes(file))).value();
    var events = (JsonArray) trace.members().get("events");
    assertFalse(events.elements().isEmpty());
    var runner = new Runner(site);
    try {
      for (var value : events.elements()) {
        var event = (JsonObject) value;
        runner.apply(event);
        if (!string(event, "op").equals("finish")) runner.retained(event);
      }
    } finally {
      runner.close();
    }
  }

  /// Holds one site's actual session and the compile held at its registry load.
  private static final class Runner {
    private final Path site;
    private final Path jar;
    private final byte[] lock;
    private final byte[] archive;
    private final ComponentRegistry.Session session = new ComponentRegistry.Session();
    private final Map<String, Object> generations = new HashMap<>();
    private final Map<String, Object> fingerprints = new HashMap<>();
    private final Set<Object> loads = new HashSet<>();
    private final Set<String> loadNames = new HashSet<>();
    private final AtomicReference<Planner.Compilation> result = new AtomicReference<>();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicBoolean endedInterrupted = new AtomicBoolean();
    private Thread worker;
    private HeldLoad held;
    private ComponentRegistry.Inspection original;
    private String running;
    private boolean cancelled;

    Runner(Path site) throws Exception {
      this.site = site;
      Path fresh = FIXTURES.resolve("components/fresh-load");
      Path source;
      try (var files = Files.list(fresh.resolve(".ae/components"))) {
        source = files.findFirst().orElseThrow();
      }
      byte[] bytes = Files.readAllBytes(source);
      String digest = Fingerprint.of(bytes).text().substring(7);
      this.jar = site.resolve(".ae/components/" + digest + ".jar");
      this.archive = bytes;
      this.lock = Files.readAllBytes(fresh.resolve("ae.lock"));
      Files.createDirectories(jar.getParent());
      Files.write(
          site.resolve("site.ae"),
          SITE.replace("COMPONENT", "fixture.fresh").getBytes(StandardCharsets.UTF_8));
      Files.writeString(site.resolve("heap.ae"), DESIGN);
      Path stored = FIXTURES.resolve("lowering/base/site/.ae");
      copyDirectory(stored.resolve("snapshots"), site.resolve(".ae/snapshots"));
      copyDirectory(stored.resolve("registry"), site.resolve(".ae/registry"));
    }

    /// Executes one fixture operation against the session or its compiler.
    void apply(JsonObject event) throws Exception {
      switch (string(event, "op")) {
        case "capture" -> capture(event);
        case "start" -> start(event);
        case "cancel" -> {
          assertEquals(running, string(event, "id"));
          cancelled = true;
          worker.interrupt();
        }
        case "finish" -> finish(event);
        case "release" -> assertEquals(running, string(event, "id"));
        case "unrelated-watch" -> Files.writeString(site.resolve("unrelated.txt"), "changed");
        default -> fail("unknown operation " + string(event, "op"));
      }
    }

    /// Captures the fixture's exact input variant and compares the real load and identity.
    private void capture(JsonObject event) throws Exception {
      String lockKind = string(event, "lock");
      String jarKind = string(event, "jar");
      if (lockKind.equals("absent")) Files.deleteIfExists(site.resolve("ae.lock"));
      else
        Files.write(
            site.resolve("ae.lock"),
            switch (lockKind) {
              case "original" -> lock;
              case "changed" ->
                  (new String(lock, StandardCharsets.UTF_8) + " ").getBytes(StandardCharsets.UTF_8);
              case "invalid" -> "{".getBytes(StandardCharsets.UTF_8);
              default -> throw new AssertionError(lockKind);
            });
      if (jarKind.equals("absent")) Files.deleteIfExists(jar);
      else
        Files.write(
            jar,
            jarKind.equals("original")
                ? archive
                : java.util.Arrays.copyOf(archive, archive.length + 1));
      if (original != null && !jarKind.equals("original")) {
        assertArrayEquals(archive, original.jarBytes().values().iterator().next());
      }
      try (var inspection = session.inspect(site)) {
        Object generation = field(inspection, "generation");
        Object known = generations.putIfAbsent(string(event, "generation"), generation);
        if (known != null) assertSame(known, generation);
        Object previous = fingerprints.putIfAbsent(string(event, "fingerprint"), generation);
        if (previous != null) assertSame(previous, generation);
        else assertEquals(fingerprints.size(), new HashSet<>(fingerprints.values()).size());
        String expected = string(event, "outcome");
        if (expected.equals("fresh") || expected.equals("empty")) {
          var loaded = ((Outcome.Done<Loaded>) inspection.outcome()).value();
          if (expected.equals("fresh")) assertTrue(loads.add(loaded.registrations().getFirst()));
          else assertTrue(loaded.registrations().isEmpty());
        } else {
          var finding = ((Outcome.Refused<Loaded>) inspection.outcome()).findings().getFirst();
          assertEquals(expected, finding.code().text() + ":" + finding.cause().text());
        }
        if (jarKind.equals("original")
            && !lockKind.equals("invalid")
            && !lockKind.equals("absent")) {
          assertArrayEquals(archive, inspection.jarBytes().values().iterator().next());
          if (original == null) original = inspection;
        }
      }
    }

    /// Starts an editor compile on its own thread and holds it once its load has captured the
    /// inputs.
    private void start(JsonObject event) throws Exception {
      running = string(event, "id");
      assertTrue(
          ((Map<?, ?>) field(session, "generations"))
              .containsValue(generations.get(string(event, "generation"))));
      assertTrue(loadNames.add(string(event, "load")));
      cancelled = false;

      worker = compileThread();
      held = HeldLoad.of(worker);
      worker.start();
      awaitHeld(held::awaitCaptured);
    }

    /// Builds the thread that compiles the stored snapshot for the editor and records how it ended.
    private Thread compileThread() throws IOException {
      var planner = new Planner(site, BUILD, session);
      var snapshot = stored(site.resolve(".ae/snapshots"));
      var registry = stored(site.resolve(".ae/registry"));
      return Thread.ofPlatform()
          .name("lifetime-compile")
          .daemon()
          .unstarted(() -> compile(planner, snapshot, registry));
    }

    /// Runs on the compile thread. A compile that ignores its interrupt still ends with the flag
    /// set, which the test reads to learn that the cancel reached it.
    private void compile(Planner planner, DigestPrefix snapshot, DigestPrefix registry) {
      try {
        result.set(planner.compileForEditor(snapshot, registry, Map.of()));
        endedInterrupted.set(Thread.currentThread().isInterrupted());
      } catch (Throwable error) {
        failure.set(error);
      }
    }

    /// Waits for the compile to reach a hold point, and reports how it died if it never does.
    private void awaitHeld(HeldWait wait) throws InterruptedException {
      try {
        wait.await();
      } catch (IllegalStateException unreached) {
        Throwable died = failure.get();
        if (died != null) unreached.addSuppressed(died);
        throw unreached;
      }
    }

    /// Lets the held compile run to its inspection's close, checks the retained generations there,
    /// then checks that the compile ended interrupted exactly when the trace cancelled it, that the
    /// fixture expects one lowering, and both products of the compile's lowering.
    private void finish(JsonObject event) throws Exception {
      assertEquals(running, string(event, "id"));
      held.releaseCaptured();
      awaitHeld(held::awaitClosing);
      retained(event);
      held.releaseClosing();

      worker.join(10_000);
      assertFalse(worker.isAlive());
      held.close();

      assertNull(failure.get());
      assertEquals(cancelled, endedInterrupted.get());
      assertEquals("once", string(event, "kind"));
      assertEquals(1, ((JsonInteger) event.members().get("lowerings")).value());

      var compilation = result.get();
      assertEditor(compilation, event);
      assertPlan(compilation, event);
    }

    private static void assertEditor(Planner.Compilation compilation, JsonObject event) {
      var editor = EditorProjection.of(compilation);
      assertTrue(
          editor.metadata().orElseThrow().kinds().stream()
              .anyMatch(kind -> kind.name().equals(string(event, "kind"))));
      assertEquals(
          string(event, "editorBlock"),
          editor
              .bound()
              .orElseThrow()
              .elements()
              .getFirst()
              .cells()
              .orElseThrow()
              .getFirst()
              .block()
              .orElseThrow());
    }

    private static void assertPlan(Planner.Compilation compilation, JsonObject event) {
      var built = ((Outcome.Done<Planner.Built>) compilation.outcome()).value();
      assertTrue(
          built.plan().files().entrySet().stream()
              .filter(entry -> entry.getKey().startsWith("cells/"))
              .anyMatch(entry -> text(entry.getValue()).contains(string(event, "planBlock"))));
    }

    /// Compares fixture names to actual generations still retained by the session.
    private void retained(JsonObject event) throws Exception {
      Set<Object> expected = new HashSet<>();
      for (var name : ((JsonArray) event.members().get("required")).elements()) {
        assertTrue(expected.add(generations.get(((JsonString) name).value())));
      }
      assertTrue(
          new HashSet<>(((Map<?, ?>) field(session, "generations")).values())
              .containsAll(expected));
    }

    void close() throws Exception {
      if (held != null) held.close();
      if (worker != null) worker.join(10_000);
    }
  }

  /// A wait for the held compile to reach one of its hold points.
  @FunctionalInterface
  private interface HeldWait {
    void await() throws InterruptedException;
  }

  private static String string(JsonObject object, String name) {
    return ((JsonString) object.members().get(name)).value();
  }

  private static Object field(Object object, String name) throws Exception {
    Field field = object.getClass().getDeclaredField(name);
    field.setAccessible(true);
    return field.get(object);
  }

  private static DigestPrefix stored(Path directory) throws IOException {
    return StoredNames.selector(directory);
  }

  private static void copyDirectory(Path from, Path to) throws IOException {
    Files.createDirectories(to);
    try (var files = Files.list(from)) {
      for (Path file : files.toList()) Files.copy(file, to.resolve(file.getFileName()));
    }
  }

  private static String text(byte[] bytes) {
    return new String(bytes, StandardCharsets.UTF_8);
  }
}
