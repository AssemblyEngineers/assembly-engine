package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.HeldLoad;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.store.StoredNames;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/// Executes the component lifetime traces against real captures and editor compiles.
///
/// HeldLoad installs a process-wide hook. Only one trace may hold it at a time.
@Execution(ExecutionMode.SAME_THREAD)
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
    try (var runner = new Runner(site)) {
      for (var value : events.elements()) {
        var event = (JsonObject) value;
        runner.apply(event);
        if (!string(event, "op").equals("finish")) runner.retained(event);
      }
    }
  }

  /// Holds one site's actual session and the compile held at its registry load.
  private static final class Runner implements AutoCloseable {
    private final Path site;
    private final Path jar;
    private final byte[] lock;
    private final byte[] archive;
    private final ComponentRegistry.Session session = new ComponentRegistry.Session();
    private final Map<String, Object> generations = new HashMap<>();
    private final Map<String, Object> fingerprints = new HashMap<>();
    private final Set<Object> loads = new HashSet<>();
    private final Set<String> loadNames = new HashSet<>();
    private HeldCompile compile;
    private ComponentRegistry.Inspection original;
    private String running;
    private boolean cancelled;
    private boolean ended;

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
      assertFalse(ended, "an event after the server ended");
      switch (string(event, "op")) {
        case "capture" -> capture(event);
        case "start" -> start(event);
        case "cancel" -> {
          assertEquals(running, string(event, "id"));
          cancelled = true;
          compile.worker.interrupt();
        }
        case "finish" -> finish(event);
        case "release" -> assertEquals(running, string(event, "id"));
        case "unrelated-watch" -> Files.writeString(site.resolve("unrelated.txt"), "changed");
        case "machine-failure" -> machineFailure(event);
        default -> fail("unknown operation " + string(event, "op"));
      }
    }

    /// A failure of the virtual machine halts the server, which a test cannot do to its own
    /// process, so nothing fails here: the process tests of `ae lsp` hold what the server does.
    /// What is checked is what the trace says of its end. A compile was running, no generation
    /// stays required, and no event follows. The held compile is ended, as the halt ends it.
    private void machineFailure(JsonObject event) {
      assertTrue(compile != null, "no compile was running");
      assertEquals(running, string(event, "id"));
      assertTrue(((JsonArray) event.members().get("required")).elements().isEmpty());
      close();
      ended = true;
    }

    /// Captures the fixture's exact input variant and compares the real load and identity.
    private void capture(JsonObject event) throws Exception {
      String lockKind = string(event, "lock");
      String jarKind = string(event, "jar");
      writeCaptureInputs(lockKind, jarKind);
      boolean originalJar = jarKind.equals("original");
      if (original != null && !originalJar) {
        assertArrayEquals(archive, original.jarBytes().values().iterator().next());
      }
      try (var inspection = session.inspect(site)) {
        assertCaptureIdentity(event, field(inspection, "generation"));
        assertCaptureOutcome(string(event, "outcome"), inspection.outcome());
        if (originalJar && !lockKind.equals("invalid") && !lockKind.equals("absent")) {
          assertArrayEquals(archive, inspection.jarBytes().values().iterator().next());
          if (original == null) original = inspection;
        }
      }
    }

    private void writeCaptureInputs(String lockKind, String jarKind) throws IOException {
      Path lockPath = site.resolve("ae.lock");
      switch (lockKind) {
        case "absent" -> Files.deleteIfExists(lockPath);
        case "original" -> Files.write(lockPath, lock);
        case "changed" ->
            Files.write(lockPath, (text(lock) + " ").getBytes(StandardCharsets.UTF_8));
        case "invalid" -> Files.writeString(lockPath, "{");
        default -> throw new AssertionError(lockKind);
      }
      switch (jarKind) {
        case "absent" -> Files.deleteIfExists(jar);
        case "original" -> Files.write(jar, archive);
        case "changed" -> Files.write(jar, Arrays.copyOf(archive, archive.length + 1));
        default -> throw new AssertionError(jarKind);
      }
    }

    private void assertCaptureIdentity(JsonObject event, Object generation) {
      Object known = generations.putIfAbsent(string(event, "generation"), generation);
      if (known != null) assertSame(known, generation);
      Object previous = fingerprints.putIfAbsent(string(event, "fingerprint"), generation);
      if (previous != null) assertSame(previous, generation);
      else assertEquals(fingerprints.size(), new HashSet<>(fingerprints.values()).size());
    }

    private void assertCaptureOutcome(String expected, Outcome<Loaded> outcome) {
      switch (expected) {
        case "fresh" ->
            assertTrue(
                loads.add(((Outcome.Done<Loaded>) outcome).value().registrations().getFirst()));
        case "empty" ->
            assertTrue(((Outcome.Done<Loaded>) outcome).value().registrations().isEmpty());
        default -> {
          var finding = ((Outcome.Refused<Loaded>) outcome).findings().getFirst();
          assertEquals(expected, finding.code().text() + ":" + finding.cause().text());
        }
      }
    }

    /// Starts an editor compile on its own thread and holds it once its load has captured the
    /// inputs.
    private void start(JsonObject event) throws Exception {
      assertTrue(compile == null, "the previous compile must finish before starting another");
      running = string(event, "id");
      assertTrue(
          ((Map<?, ?>) field(session, "generations"))
              .containsValue(generations.get(string(event, "generation"))));
      assertTrue(loadNames.add(string(event, "load")));
      cancelled = false;

      var planner = new Planner(site, BUILD, session);
      var snapshot = stored(site.resolve(".ae/snapshots"));
      var registry = stored(site.resolve(".ae/registry"));
      compile = new HeldCompile(planner, snapshot, registry);
      compile.worker.start();
      compile.awaitHeld(compile.held::awaitCaptured);
    }

    /// Lets the held compile run to its inspection's close, checks the retained generations there,
    /// then checks that the compile ended interrupted exactly when the trace cancelled it, that the
    /// fixture expects one lowering, and both products of the compile's lowering.
    private void finish(JsonObject event) throws Exception {
      assertEquals(running, string(event, "id"));
      compile.held.releaseCaptured();
      compile.awaitHeld(compile.held::awaitClosing);
      retained(event);
      compile.held.releaseClosing();
      var completed = compile.completed();
      close();

      assertEquals(cancelled, completed.interrupted());
      assertEquals("once", string(event, "kind"));
      assertEquals(1, ((JsonInteger) event.members().get("lowerings")).value());

      assertEditor(completed.compilation(), event);
      assertPlan(completed.compilation(), event);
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
      var compiled = ((Outcome.Done<CompiledPlan>) compilation.outcome()).value();
      assertTrue(
          compiled.files().files().entrySet().stream()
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

    @Override
    public void close() {
      if (compile != null) {
        compile.close();
        compile = null;
      }
    }
  }

  /// The compile product and whether cancellation was still visible when it returned.
  private record CompletedCompile(Planner.Compilation compilation, boolean interrupted) {}

  /// Owns the hook and the result of a single worker, including any failure before publication.
  private static final class HeldCompile implements AutoCloseable {
    private final FutureTask<CompletedCompile> result;
    private final Thread worker;
    private final HeldLoad held;

    HeldCompile(Planner planner, DigestPrefix snapshot, DigestPrefix registry) {
      result =
          new FutureTask<>(() -> {
            var compilation = planner.compileForEditor(snapshot, registry, Map.of());
            // The held load preserves the interrupt so the trace can check that cancel reached it.
            return new CompletedCompile(compilation, Thread.currentThread().isInterrupted());
          });
      worker = Thread.ofPlatform().name("lifetime-compile").daemon().unstarted(result);
      held = HeldLoad.of(worker);
    }

    void awaitHeld(HeldWait wait) throws InterruptedException {
      try {
        wait.await();
      } catch (IllegalStateException unreached) {
        if (result.state() == Future.State.FAILED) unreached.addSuppressed(result.exceptionNow());
        throw unreached;
      }
    }

    CompletedCompile completed() throws Exception {
      join();
      return result.get();
    }

    private void join() throws InterruptedException {
      assertTrue(worker.join(Duration.ofSeconds(10)), "the compile thread did not exit");
    }

    @Override
    public void close() {
      held.close();
      if (!worker.isAlive()) return;
      try {
        join();
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError("interrupted while joining the compile thread", interrupted);
      }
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
