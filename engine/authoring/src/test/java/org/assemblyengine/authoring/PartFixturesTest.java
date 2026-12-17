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
import org.junit.jupiter.api.TestFactory;

/// Exercises each site fixture through the registry and the worker's part loader.
class PartFixturesTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring");

  @TestFactory
  Stream<DynamicTest> siteCases() throws IOException {
    List<Path> sites;
    try (Stream<Path> entries = Files.list(FIXTURES)) {
      sites =
          entries.filter(path -> Files.isRegularFile(path.resolve("ae.lock"))).sorted().toList();
    }
    assertFalse(sites.isEmpty(), "the authoring fixtures hold no site");
    return sites.stream().map(site -> dynamicTest(site.getFileName().toString(), () -> site(site)));
  }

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
          lines(findings), refused.findings().stream().map(PartFixturesTest::line).toList());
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

  private static String line(Finding finding) {
    var file = assertInstanceOf(Place.WholeFile.class, finding.place());
    String named = finding instanceof Finding.Named n ? n.name() : "-";
    return finding.code().text() + " " + finding.cause().text() + " " + file.path() + " " + named;
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}
