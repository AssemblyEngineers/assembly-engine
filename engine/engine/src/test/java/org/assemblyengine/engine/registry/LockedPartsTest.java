package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.solve.LockedComponent;
import org.assemblyengine.engine.solve.PartClasses;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins what the worker is given of a load's components: each jar read again by its locked
/// fingerprint, the packages and closure of each engine part, each authoring part read as a jar,
/// and the finding a load would give for a jar that no longer keeps its rules.
class LockedPartsTest {
  private static final int EXPECTED_LOCKED_PART_COUNT = 3;
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "authoring");
  private static final Pattern LOCKED =
      Pattern.compile("\"([a-z0-9_.]+)\": \"(sha256:[0-9a-f]{64})\"");

  private static SortedMap<String, Fingerprint> locked(Path site) throws IOException {
    var locked = new TreeMap<String, Fingerprint>(CodePointOrder.INSTANCE);
    Matcher entry =
        LOCKED.matcher(Files.readString(site.resolve("ae.lock"), StandardCharsets.UTF_8));
    while (entry.find()) {
      locked.put(entry.group(1), new Fingerprint(entry.group(2)));
    }
    return locked;
  }

  private static List<LockedComponent> read(Path site) throws IOException {
    return switch (LockedParts.read(site, locked(site))) {
      case Outcome.Done<List<LockedComponent>>(List<LockedComponent> components) -> components;
      case Outcome.Refused<List<LockedComponent>> refused ->
          throw new AssertionError(refused.findings().toString());
    };
  }

  @Test
  void eachComponentGivesItsPackagesClosurePartAndEngineLoader() throws Exception {
    List<LockedComponent> components = read(FIXTURES.resolve("worker-routes"));

    assertEquals(
        List.of("fixture.earthworks", "fixture.infrastructure", "fixture.transport"),
        components.stream().map(LockedComponent::id).toList());
    LockedComponent transport = components.get(2);
    assertEquals(List.of("fixture.earthworks", "fixture.infrastructure"), transport.closure());
    assertEquals(List.of(), components.get(0).closure());
    assertEquals(List.of("fixture.transport", "fixture.transport.geometry"), transport.packages());
    assertTrue(transport.path().startsWith(".ae/components/") && transport.path().endsWith(".jar"));

    LockedComponent.AuthoringPart part = transport.authoring().orElseThrow();
    assertEquals("fixture.transport.authoring.Tools", part.entry());
    var classes = assertInstanceOf(PartClasses.Read.class, part.classes());
    assertTrue(
        classes.names().contains("fixture.transport.authoring.Planner"),
        classes.names().toString());
    assertTrue(classes.names().contains("org.w3c.dom.Node"), classes.names().toString());
    assertEquals(
        List.of("fixture.infrastructure.authoring.network"),
        components.get(1).authoring().orElseThrow().exports());

    assertEquals(
        transport.engine(),
        transport.engine().loadClass("fixture.transport.geometry.Curve").getClassLoader());
    assertEquals(
        components.get(0).engine(),
        transport.engine().loadClass("fixture.earthworks.grade.Slope").getClassLoader(),
        "an engine export of the closure comes from its own component's loader");
  }

  @Test
  void aPartThatIsNoJarGivesTheCauseOfTheJarRuleItBreaks() throws IOException {
    List<LockedComponent> components = read(FIXTURES.resolve("worker-part-jar"));

    var causes = new TreeMap<String, Cause>(CodePointOrder.INSTANCE);
    for (LockedComponent component : components) {
      if (component.authoring().orElseThrow().classes()
          instanceof PartClasses.Refused(Cause cause)) {
        causes.put(component.id(), cause);
      }
    }
    assertEquals(Cause.NOT_A_ZIP, causes.get("fixture.garbled"));
    assertEquals(Cause.ENTRIES_TOO_LARGE, causes.get("fixture.swollen"));
    assertEquals(Cause.NAME_MISMATCH, causes.get("fixture.renamed"));
    assertEquals(Cause.CRC_MISMATCH, causes.get("fixture.checked"));
    assertEquals(Cause.DUPLICATE_ENTRY, causes.get("fixture.repeated"));
    assertEquals(Cause.DUPLICATE_CLASS, causes.get("fixture.doubled"));
    assertEquals(Cause.INVALID_MANIFEST, causes.get("fixture.manifested"));
    assertEquals(Cause.CLASS_PATH, causes.get("fixture.pathed"));
    assertEquals(Cause.VERSIONED_CLASSES, causes.get("fixture.versioned"));
    assertTrue(!causes.containsKey("fixture.sound"), causes.toString());
  }

  @Test
  void aJarWhoseBytesChangedSinceTheLoadGivesTheFindingALoadWouldAndNoComponent(@TempDir Path site)
      throws IOException {
    copy(FIXTURES.resolve("worker-routes"), site);
    SortedMap<String, Fingerprint> locked = locked(site);
    Path changed = site.resolve(Jar.path(locked.get("fixture.infrastructure")));
    Files.write(changed, new byte[] {0}, StandardOpenOption.APPEND);
    Files.delete(site.resolve(Jar.path(locked.get("fixture.transport"))));

    var refused = assertInstanceOf(Outcome.Refused.class, LockedParts.read(site, locked));
    assertEquals(
        List.of(
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.FINGERPRINT_MISMATCH,
                new Place.WholeFile(Jar.path(locked.get("fixture.infrastructure"))),
                "fixture.infrastructure"),
            new Finding.Named(
                Code.LOCK_COMPONENT,
                Cause.MISSING,
                new Place.WholeFile(Jar.path(locked.get("fixture.transport"))),
                "fixture.transport")),
        refused.findings());
  }

  @Test
  void aJarWhosePartsAreNotAsDeclaredGivesItsPartFinding() throws IOException {
    var refused =
        assertInstanceOf(
            Outcome.Refused.class,
            LockedParts.read(
                FIXTURES.resolve("undeclared-part"), locked(FIXTURES.resolve("undeclared-part"))));

    assertEquals(
        Files.readString(FIXTURES.resolve("undeclared-part/findings.txt"), StandardCharsets.UTF_8)
            .lines()
            .toList(),
        ((List<?>) refused.findings())
            .stream()
                .map(Finding.Named.class::cast)
                .map(finding ->
                    finding.code().text()
                        + " "
                        + finding.cause().text()
                        + " "
                        + ((Place.WholeFile) finding.place()).path()
                        + " "
                        + finding.name())
                .toList());
  }

  @Test
  void theFacadeTakesFingerprintsAsTheLockWritesThem() throws IOException {
    Path site = FIXTURES.resolve("parts-declared");
    var written = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    locked(site).forEach((id, fingerprint) -> written.put(id, fingerprint.text()));

    assertInstanceOf(Outcome.Done.class, new Engine(site).authoringParts(written));
    written.put("fixture.roads", "sha256:ABC");
    assertThrows(IllegalArgumentException.class, () -> new Engine(site).authoringParts(written));
  }

  @Test
  void retainedPartsIgnoreOverwrittenPathsAndRefuseMissingBytes(@TempDir Path site)
      throws IOException {
    copy(FIXTURES.resolve("worker-routes"), site);
    SortedMap<String, Fingerprint> locked = locked(site);
    var written = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    var captured = new LinkedHashMap<Fingerprint, byte[]>();
    for (var entry : locked.entrySet()) {
      written.put(entry.getKey(), entry.getValue().text());
      String path = Jar.path(entry.getValue());
      captured.put(entry.getValue(), Files.readAllBytes(site.resolve(path)));
      Files.write(site.resolve(path), new byte[] {0});
    }

    var engine = new Engine(site);
    var loaded = assertInstanceOf(Outcome.Done.class, LockedParts.read(locked, captured));
    assertEquals(EXPECTED_LOCKED_PART_COUNT, ((List<?>) loaded.value()).size());
    assertInstanceOf(Outcome.Refused.class, engine.authoringParts(written));
    var incomplete = new LinkedHashMap<>(captured);
    incomplete.remove(locked.get("fixture.infrastructure"));
    var refused = assertInstanceOf(Outcome.Refused.class, LockedParts.read(locked, incomplete));
    assertEquals(Cause.MISSING, ((Finding.Named) refused.findings().getFirst()).cause());
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target);
        }
      }
    }
  }
}
