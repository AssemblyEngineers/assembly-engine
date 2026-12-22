package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Outcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Solves the walls of the `solver-kits` cases in the worker, whose solver builds each wall from
/// its kit as the lowerer does, and compares what the solver was told with the case's files and
/// with the cells of a plan of the same site.
class SolverKitConformanceTest {
  private static final Path FIXTURES = Path.of(System.getProperty("assembly.fixtureRoot"));
  private static final Path CASES = FIXTURES.resolve("solver-kits");
  private static final Path STORED = FIXTURES.resolve("lowering/base/site/.ae");
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COMPONENT = "fixture.kitsolve";
  private static final List<String> AUTHORING = List.of("authoring/Entry");
  private static final List<String> ENGINE =
      List.of(
          "engine/Entry",
          "engine/Entry$Probe",
          "engine/Entry$Wall",
          "shared/Walls",
          "shared/Walls$Painter");

  @TempDir Path site;

  @Test
  void theSolverAndTheLowererGetOneKit() throws Exception {
    lay("kit-solve-walls");
    Map<String, String> told = new TreeMap<>();
    for (String element : List.of("climbing", "eastward", "plunge", "southward", "vaned")) {
      told.put(element, solved(element));
      assertEquals(expected("kit-solve-walls", element + ".txt"), told.get(element), element);
    }

    Map<String, String> planned = planned();
    for (var wall : told.entrySet()) {
      assertEquals(planned.get(wall.getKey()), wall.getValue(), wall.getKey());
    }
    // Walls that run other ways and climb other ways have other blocks, or this proves little.
    assertNotEquals(told.get("climbing"), told.get("plunge"));
  }

  @Test
  void aSolverCatchesTheRefusalOfABlockItsKitCannotTurn() throws Exception {
    lay("kit-solve-unturnable");

    assertEquals(expected("kit-solve-unturnable", "vaned.txt"), solved("vaned"));
  }

  @Test
  void noSolverStartsOverAKitWithAFinding() throws Exception {
    lay("kit-solve-broken");

    var run = CaseFiles.run(arguments("eastward"), site);

    assertNotEquals(0, run.status(), run::printed);
    assertEquals(
        Files.readAllLines(CASES.resolve("kit-solve-broken/findings.txt")),
        CaseFiles.printedFindings(run.printed()),
        run::printed);
    assertFalse(Files.exists(site.resolve(".ae/jobs")), "no job was made");
  }

  private static List<String> arguments(String element) throws IOException {
    return List.of(
        "solve",
        element,
        "--component",
        COMPONENT,
        "--solver",
        "cells",
        "--snapshot",
        digits("snapshots"),
        "--registry",
        digits("registry"));
  }

  /// The digits of the one file the shared store holds of a kind.
  private static String digits(String store) throws IOException {
    try (Stream<Path> files = Files.list(STORED.resolve(store))) {
      String name = files.findFirst().orElseThrow().getFileName().toString();
      return name.substring(0, name.length() - ".json".length());
    }
  }

  private static String expected(String name, String file) throws IOException {
    return Files.readString(CASES.resolve(name).resolve(file));
  }

  /// The payload the solver gave for one element.
  private String solved(String element) throws Exception {
    var args = new ArrayList<>(List.of("--json"));
    args.addAll(arguments(element));
    var run = CaseFiles.run(args, site);
    assertEquals(0, run.status(), run::printed);
    JsonNode result = JSON.readTree(run.out().lines().toList().getLast()).path("result");
    assertEquals("done", result.path("outcome").asString(), run::printed);
    Path job = site.resolve(".ae/jobs").resolve(result.path("job").asString());
    byte[] solution = Files.readAllBytes(job.resolve("solution"));
    return StandardCharsets.UTF_8.decode(Engine.solvedPayload(solution, "answer")).toString();
  }

  /// The cells a plan of the site gives each element, written as the solver writes them.
  private Map<String, String> planned() throws Exception {
    var outcome =
        new Engine(site)
            .plan(new DigestPrefix(digits("snapshots")), new DigestPrefix(digits("registry")));
    if (!(outcome instanceof Outcome.Done(var plan))) {
      throw new AssertionError(outcome);
    }
    var cells = new ArrayList<JsonNode>();
    try (var files = Files.list(site.resolve(plan.path()).resolve("cells"))) {
      for (Path file : files.sorted().toList()) {
        JSON.readTree(Files.readAllBytes(file)).forEach(cells::add);
      }
    }
    cells.sort(
        Comparator.comparingLong((JsonNode cell) -> cell.path("at").get(1).asLong())
            .thenComparingLong(cell -> cell.path("at").get(2).asLong())
            .thenComparingLong(cell -> cell.path("at").get(0).asLong()));
    var planned = new TreeMap<String, String>();
    for (JsonNode cell : cells) {
      planned.merge(cell.path("owner").path("element").asString(), line(cell), String::concat);
    }
    return planned;
  }

  private static String line(JsonNode cell) {
    var at = cell.path("at");
    var properties = new TreeMap<String, String>();
    for (var property : cell.path("to").path("properties").properties()) {
      properties.put(property.getKey(), property.getValue().asString());
    }
    var line = new StringBuilder();
    line.append(at.get(0).asLong()).append(' ').append(at.get(1).asLong()).append(' ');
    line.append(at.get(2).asLong()).append(' ').append(cell.path("to").path("block").asString());
    properties.forEach((name, value) -> line.append(' ').append(name).append('=').append(value));
    return line.append('\n').toString();
  }

  /// Makes the site of a case: its files, the stored snapshot and registry of the lowering cases,
  /// and the component's jar with its lock.
  private void lay(String name) throws IOException {
    for (Path root : List.of(CASES.resolve(name), STORED)) {
      Path target = root.equals(STORED) ? site.resolve(".ae") : site;
      try (Stream<Path> files = Files.walk(root)) {
        for (Path file : files.filter(Files::isRegularFile).toList()) {
          Path copy = target.resolve(root.relativize(file).toString());
          Files.createDirectories(Objects.requireNonNull(copy.getParent()));
          Files.copy(file, copy);
        }
      }
    }
    install();
  }

  private void install() throws IOException {
    byte[] authoring = FixtureZip.write(entries(AUTHORING));
    var descriptor =
        """
        {"id":"fixture.kitsolve","api":"0.5.24","entry":"fixture.kitsolve.engine.Entry",
         "requires":[],"exports":[],"authoring":{"api":"0.2.4",
         "entry":"fixture.kitsolve.authoring.Entry","exports":[]}}
        """;
    var entries = new ArrayList<>(entries(ENGINE));
    entries.add(
        new FixtureZip.Entry("META-INF/assembly/authoring.jar", new FixtureZip.Bytes(authoring)));
    entries.add(
        new FixtureZip.Entry(
            "component.json", new FixtureZip.Bytes(descriptor.getBytes(StandardCharsets.UTF_8))));
    byte[] jar = FixtureZip.write(entries);
    Fingerprint print = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(print.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        """
        {"components":{"%s":"%s"},"libraries":{}}
        """
            .formatted(COMPONENT, print.text()));
  }

  private static List<FixtureZip.Entry> entries(List<String> classes) throws IOException {
    var entries = new ArrayList<FixtureZip.Entry>();
    for (String name : classes) {
      String path = "fixture/kitsolve/" + name + ".class";
      try (var input =
          Objects.requireNonNull(SolverKitConformanceTest.class.getResourceAsStream("/" + path))) {
        entries.add(new FixtureZip.Entry(path, new FixtureZip.Bytes(input.readAllBytes())));
      }
    }
    return entries;
  }
}
