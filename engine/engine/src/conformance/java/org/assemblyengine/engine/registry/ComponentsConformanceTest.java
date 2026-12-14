package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs every case under `engine/conformance/fixtures/components` through the component registry.
/// Each case is a site directory, and a load of it is expected to give the case's outcome file: the
/// findings of `findings.txt`, the registrations of `registrations.txt`, or a throwable whose chain
/// of causes is `thrown.txt`. In a case whose files give findings of the lock, a component or a
/// library, each class that a jar holds and the registry could read has a major version the Java
/// Virtual Machine refuses, so a load that defined one, even without initializing it, would throw
/// instead of giving the findings. The cases are found by listing the directory, so a new case runs
/// without a change here and an empty directory fails.
class ComponentsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "components");

  @TestFactory
  Stream<DynamicTest> everyCase() throws IOException {
    return cases(FIXTURES);
  }

  /// One test for each case directory of a fixture directory laid out like this one's, which
  /// another contract's fixtures share when they pin what a load gives.
  static Stream<DynamicTest> cases(Path fixtures) throws IOException {
    return cases(fixtures, directory -> true);
  }

  /// The same for a fixture directory that also holds cases of another kind, which `site` tells
  /// apart.
  static Stream<DynamicTest> cases(Path fixtures, Predicate<Path> site) throws IOException {
    List<Path> cases;
    try (Stream<Path> entries = Files.list(fixtures)) {
      cases = entries.filter(Files::isDirectory).filter(site).sorted().toList();
    }
    assertFalse(cases.isEmpty(), "the fixtures at " + fixtures + " hold no case");
    return cases.stream()
        .map(directory -> dynamicTest(directory.getFileName().toString(), () -> run(directory)));
  }

  private static void run(Path site) throws IOException {
    Path findings = site.resolve("findings.txt");
    Path registrations = site.resolve("registrations.txt");
    Path thrown = site.resolve("thrown.txt");
    if (Files.exists(thrown)) {
      Throwable failure = assertThrows(Throwable.class, () -> ComponentRegistry.load(site));
      var chain = new ArrayList<String>();
      for (Throwable link = failure; link != null; link = link.getCause()) {
        chain.add(link.getClass().getName());
      }
      assertEquals(lines(thrown), chain, "the thrown chain of causes");
      return;
    }

    Outcome<Loaded> load = ComponentRegistry.load(site);
    if (Files.exists(findings)) {
      var refused = (Outcome.Refused<Loaded>) load;
      assertEquals(
          lines(findings),
          refused.findings().stream().map(ComponentsConformanceTest::line).toList(),
          "the findings");
      Path scanMessages = site.resolve("class-refusals.txt");
      if (Files.exists(scanMessages)) {
        assertEquals(
            lines(scanMessages),
            refused.findings().stream()
                .filter(finding ->
                    finding instanceof Finding.Named named
                        && named.code() == Code.LOCK_COMPONENT
                        && !named.reason().isEmpty())
                .map(Finding::message)
                .toList(),
            "the class scan messages");
      }
      return;
    }

    var loaded = ((Outcome.Done<Loaded>) load).value();
    assertEquals(lines(registrations), registrations(loaded), "the registrations");

    // A load starts from nothing another load left, so a component that counts its runs of
    // `register` in a static field registers the same again.
    var again = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();
    assertEquals(lines(registrations), registrations(again), "the registrations of a second load");
  }

  private static List<String> registrations(Loaded loaded) {
    return loaded.registrations().stream().map(r -> r.name() + " " + r.component()).toList();
  }

  /// A finding as `findings.txt` writes it: code, cause, place and named part, or `-` for none.
  private static String line(Finding finding) {
    var file = assertInstanceOf(Place.WholeFile.class, finding.place());
    String named = finding instanceof Finding.Named n ? n.name() : "-";
    return finding.code().text() + " " + finding.cause().text() + " " + file.path() + " " + named;
  }

  private static List<String> lines(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8).lines().toList();
  }
}
