package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.solve.LockedComponent;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Runs the site, session, settings and job cases through the worker's core. A site case is loaded
/// by the component registry, and a load that registers is followed by the worker: the components
/// of the load are read again by their locked fingerprints, each authoring part is judged, each
/// name the case lists is looked up by the class loader of the part that names it, and the parts
/// are constructed and registered. A session case drives a scripted tool through the worker's
/// sessions, a settings case reads a site's settings as a solver does, and a job case runs a
/// scripted solver through a job. The cases are found by listing the directory, so a new case runs
/// without a change here and an empty directory fails. Process lifetime cases require the packaged
/// worker and are outside this core run.
class CoreAuthoringConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(directory -> !directory.getFileName().toString().equals("api"))
              .sorted()
              .toList();
    }
    assertFalse(cases.isEmpty(), "the authoring fixtures hold no case");
    for (Path directory : cases) {
      assertTrue(core(directory) != process(directory), directory + " has an unknown case layout");
    }
    assertTrue(cases.stream().anyMatch(CoreAuthoringConformanceTest::core), "no core cases");
    return cases.stream()
        .filter(CoreAuthoringConformanceTest::core)
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static boolean core(Path directory) {
    return Files.exists(directory.resolve("ae.lock"))
        || Files.exists(directory.resolve("session.txt"))
        || Files.exists(directory.resolve("settings.txt"))
        || Files.exists(directory.resolve("job.txt"));
  }

  private static boolean process(Path directory) {
    return Files.exists(directory.resolve("lifetime.txt"))
        || Files.exists(directory.resolve("assignment.txt"));
  }

  @Test
  void caseScopeDistinguishesCoreFromWorkerProcessCases() {
    assertTrue(core(FIXTURES.resolve("session-drag")));
    assertFalse(process(FIXTURES.resolve("session-drag")));
    assertTrue(process(FIXTURES.resolve("worker-load-lifetime")));
    assertTrue(process(FIXTURES.resolve("worker-load-assignment")));
    assertFalse(core(FIXTURES.resolve("worker-load-lifetime")));
    assertFalse(core(FIXTURES.resolve("worker-load-assignment")));
    assertFalse(core(FIXTURES.resolve("api")));
    assertFalse(process(FIXTURES.resolve("api")));
  }

  private static void run(Path directory) throws Exception {
    if (Files.exists(directory.resolve("ae.lock"))) {
      site(directory);
    } else if (Files.exists(directory.resolve("session.txt"))) {
      SessionCases.run(lines(directory.resolve("session.txt")));
    } else if (Files.exists(directory.resolve("settings.txt"))) {
      SettingsCases.run(
          lines(directory.resolve("settings.txt")), lines(directory.resolve("reads.txt")));
    } else if (Files.exists(directory.resolve("job.txt"))) {
      JobCases.run(lines(directory.resolve("job.txt")));
    } else {
      fail(directory + " is no case the worker's conformance knows");
    }
  }

  /// A site case: the worker follows a load that registers, and follows none other.
  private static void site(Path site) throws IOException {
    Path worker = site.resolve("worker");
    boolean registers;
    try {
      registers = ComponentRegistry.load(site) instanceof Outcome.Done<Loaded>;
    } catch (RuntimeException | LinkageError thrown) {
      registers = false;
    }
    if (!registers) {
      assertFalse(Files.exists(worker), "a load that does not register has no worker outcome");
      return;
    }
    if (!Files.exists(worker)) {
      assertTrue(
          locked(site).isEmpty() || !declaresAuthoring(site),
          "a load that registers with an authoring part declared has a worker outcome");
      return;
    }

    List<LockedComponent> components =
        switch (new Engine(site).authoringParts(locked(site))) {
          case Outcome.Done<List<LockedComponent>>(List<LockedComponent> value) -> value;
          case Outcome.Refused<List<LockedComponent>> refused ->
              fail("the jars of a load that registered are refused: " + refused.findings());
        };

    Path findings = worker.resolve("findings.txt");
    if (Files.exists(findings)) {
      var refused =
          assertInstanceOf(
              PartsLoad.Refused.class, AuthoringParts.load(components, List.of()), "the load");
      assertEquals(
          lines(findings),
          refused.findings().stream().map(CoreAuthoringConformanceTest::line).toList(),
          "the findings of the parts");
      return;
    }

    Path lookups = worker.resolve("lookups.txt");
    if (Files.exists(lookups)) {
      SortedMap<String, PartClassLoader> loaders = PartLoaders.of(components);
      for (String line : lines(lookups)) {
        String[] fields = line.split(" ", -1);
        assertEquals(fields[2], lookup(loaders.get(fields[0]), fields[1]), "the lookup " + line);
      }
    }

    PartsLoad load = AuthoringParts.load(components, List.of());
    Path thrown = worker.resolve("thrown.txt");
    if (Files.exists(thrown)) {
      var threw = assertInstanceOf(PartsLoad.Threw.class, load, "the load");
      var chain = new ArrayList<String>();
      for (Throwable link = threw.thrown(); link != null; link = link.getCause()) {
        chain.add(link.getClass().getName());
      }
      assertEquals(lines(thrown), chain, "the thrown chain of causes");
      return;
    }
    var loaded = assertInstanceOf(PartsLoad.Loaded.class, load, "the load");
    assertEquals(lines(worker.resolve("parts.txt")), loaded.catalog().parts(), "the parts");
  }

  /// What a name resolves to from a part: `platform`, `api`, the part or engine part whose class
  /// loader defines it, or `missing`.
  private static String lookup(PartClassLoader loader, String name) {
    Class<?> found;
    try {
      found = loader.loadClass(name);
    } catch (ClassNotFoundException notFound) {
      return "missing";
    }
    ClassLoader defining = found.getClassLoader();
    if (defining == null || defining.equals(ClassLoader.getPlatformClassLoader())) {
      return "platform";
    }
    if (defining.equals(Authoring.class.getClassLoader())) {
      return "api";
    }
    if (defining instanceof PartClassLoader) {
      return defining.getName();
    }
    return defining.getName() + "/engine";
  }

  /// The fingerprint of each component the case's lock names, by id.
  private static SortedMap<String, String> locked(Path site) throws IOException {
    var locked = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    if (CanonicalJson.readValue(Files.readAllBytes(site.resolve("ae.lock")))
            instanceof ReadResult.Accepted(JsonObject lock)
        && lock.members().get("components") instanceof JsonObject components) {
      for (var entry : components.members().entrySet()) {
        JsonValue value = entry.getValue();
        if (value instanceof JsonString(String fingerprint)) {
          locked.put(entry.getKey(), fingerprint);
        }
      }
    }
    return locked;
  }

  private static boolean declaresAuthoring(Path site) throws IOException {
    try (Stream<Path> files = Files.walk(site.resolve("parts"))) {
      return files.anyMatch(path -> path.getFileName().toString().equals("authoring"));
    } catch (java.nio.file.NoSuchFileException noParts) {
      return false;
    }
  }

  /// A finding as `findings.txt` writes it: code, cause, place and named part.
  private static String line(Finding finding) {
    var file = assertInstanceOf(Place.WholeFile.class, finding.place());
    String named = finding instanceof Finding.Named n ? n.name() : "-";
    return finding.code().text() + " " + finding.cause().text() + " " + file.path() + " " + named;
  }

  static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}
